#!/usr/bin/env python3
"""Convert a GitBook directory with SUMMARY.md to an EPUB using Pandoc 3.8+."""

import argparse
import hashlib
import json
import mimetypes
import re
import shutil
import subprocess
import tempfile
from dataclasses import dataclass
from html import escape
from html.parser import HTMLParser
from pathlib import Path
from urllib.parse import unquote, urlsplit
from xml.etree import ElementTree as ET
from zipfile import ZIP_DEFLATED, ZipFile

SUMMARY = re.compile(r"^(\s*)[*+-]\s+\[([^\]]*)\]\(([^)]+)\)")
XHTML = "http://www.w3.org/1999/xhtml"
OPF = "http://www.idpf.org/2007/opf"
NCX = "http://www.daisy.org/z3986/2005/ncx/"
VOID = set("area base br col embed hr img input link meta param source track wbr".split())


@dataclass
class Chapter:
    path: Path
    title: str
    depth: int
    identifier: str
    blocks: list
    anchors: dict


def inside(root, source, url):
    relative = unquote(urlsplit(url).path)
    if relative.startswith("/"):
        return None
    path = (source / relative).resolve()
    return path if path.is_relative_to(root) and path.is_file() else None


def nodes(tree):
    if isinstance(tree, list):
        for child in tree:
            yield from nodes(child)
    elif isinstance(tree, dict):
        if "t" in tree:
            yield tree
        yield from nodes(tree.get("c", []))


def pandoc_json(source):
    result = subprocess.run(
        ["pandoc", "-f", "markdown+gfm_auto_identifiers", "-t", "json", str(source)],
        check=True, stdout=subprocess.PIPE,
    )
    return json.loads(result.stdout)


def make_chapters(root):
    entries = []
    seen = set()
    for line in (root / "SUMMARY.md").read_text(encoding="utf-8").splitlines():
        match = SUMMARY.match(line)
        if not match:
            continue
        indent, title, link = match.groups()
        if urlsplit(link).scheme or link.startswith(("#", "//")):
            continue
        path = inside(root, root, link.strip().strip("<>"))
        if path is None or path in seen:
            continue
        seen.add(path)
        entries.append((len(indent.expandtabs(4)), title, path))
    depths = sorted({indent for indent, _, _ in entries})
    chapters = []
    api_version = None
    for order, (indent, title, path) in enumerate(entries, 1):
        document = pandoc_json(path)
        api_version = document["pandoc-api-version"]
        identifier = f"chapter-{order}"
        blocks = document["blocks"]
        anchors = {}
        if blocks and blocks[0]["t"] == "Header" and blocks[0]["c"][0] == 1:
            head = blocks.pop(0)
            anchors[head["c"][1][0]] = identifier
        for node in nodes(blocks):
            if node["t"] == "Header":
                level, attrs, _ = node["c"]
                old = attrs[0]
                attrs[0] = f"{identifier}-{old}"
                anchors[old] = attrs[0]
                node["c"][0] = min(6, level + 2)
        heading = {"t": "Header", "c": [1, [identifier, [], []], [{"t": "Str", "c": title}]]}
        chapters.append(Chapter(path, title, depths.index(indent), identifier, [heading, *blocks], anchors))
    if not any(chapter.blocks[1:] for chapter in chapters):
        raise ValueError("SUMMARY.md contains no readable chapter content")
    return api_version, chapters


class RawXhtml(HTMLParser):
    """Normalize void elements and resolve images found inside raw HTML nodes."""

    def __init__(self, asset_url):
        super().__init__(convert_charrefs=False)
        self.output = []
        self.asset_url = asset_url

    def handle_starttag(self, tag, attrs):
        self.add_tag(tag, attrs, tag in VOID)

    def handle_startendtag(self, tag, attrs):
        self.add_tag(tag, attrs, True)

    def add_tag(self, tag, attrs, closed):
        values = dict(attrs)
        if tag == "img" and "src" in values:
            source = self.asset_url(values["src"] or "", image=True)
            if not source:
                self.output.append(escape(values.get("alt") or ""))
                return
            values["src"] = source
        attributes = "".join(f' {key}="{escape(value if value is not None else key, quote=True)}"'
                             for key, value in values.items())
        self.output.append(f"<{tag}{attributes}{' /' if closed else ''}>")

    def handle_endtag(self, tag):
        if tag not in VOID:
            self.output.append(f"</{tag}>")

    def handle_data(self, data):
        self.output.append(escape(data, quote=False))

    def handle_entityref(self, name):
        from html import unescape
        self.output.append(escape(unescape(f"&{name};"), quote=False))

    def handle_charref(self, name):
        self.output.append(f"&#{name};")

    def handle_comment(self, data):
        pass


def rewrite_chapters(root, chapters, assets_dir):
    by_path = {chapter.path: chapter for chapter in chapters}
    attachments = {}
    images = {}
    for chapter in chapters:
        def asset_url(url, image):
            parsed = urlsplit(url)
            if parsed.scheme or parsed.netloc:
                return "" if image else url
            item = inside(root, chapter.path.parent, url)
            if not item:
                return ""
            suffix = re.sub(r"[^a-z0-9.]", "", item.suffix.lower())[:12]
            key = hashlib.sha256(item.relative_to(root).as_posix().encode()).hexdigest()[:16] + suffix
            if image:
                if item not in images:
                    shutil.copy2(item, assets_dir / key)
                    images[item] = key
                return key
            attachments[key] = item
            return "../attachments/" + key

        def link_url(url):
            parsed = urlsplit(url)
            if parsed.scheme or parsed.netloc:
                return url
            destination = chapter if not parsed.path else by_path.get(inside(root, chapter.path.parent, url))
            if destination:
                fragment = unquote(parsed.fragment)
                return "#" + destination.anchors.get(fragment, destination.identifier)
            return asset_url(url, image=False)

        for node in nodes(chapter.blocks):
            typ = node["t"]
            if typ in ("Link", "Image"):
                attrs, label, (url, title) = node["c"]
                new_url = asset_url(url, image=True) if typ == "Image" else link_url(url)
                if new_url:
                    node["c"] = [attrs, label, [new_url, title]]
                else:
                    node.update(t="Span", c=[attrs, label])
            elif typ in ("RawInline", "RawBlock") and node["c"][0] == "html":
                parser = RawXhtml(asset_url)
                parser.feed(node["c"][1])
                parser.close()
                node["c"][1] = "".join(parser.output)
    return attachments


def local_name(tag):
    return tag.rsplit("}", 1)[-1]


def nest_entries(container, items, chapters, tag):
    for item in list(container):
        container.remove(item)
    parents = [(0, container)]
    for item, chapter in zip(items, chapters, strict=True):
        while len(parents) > 1 and parents[-1][0] >= chapter.depth + 1:
            parents.pop()
        parent = parents[-1][1]
        parent.append(item)
        children = item if tag is None else ET.SubElement(item, tag)
        parents.append((chapter.depth + 1, children))
    if tag is not None:
        for entry in container.iter(tag):
            for child in list(entry):
                nested = child.find(tag)
                if nested is not None and not len(nested):
                    child.remove(nested)


def validate_publication(source, output, chapters, attachments):
    from posixpath import dirname, join, normpath

    with ZipFile(source) as original:
        names = set(original.namelist())
        pages = {name: ET.fromstring(original.read(name)) for name in names if name.endswith(".xhtml")}
        nav = next(name for name in pages if name.endswith("/nav.xhtml"))
        publication = pages[nav]
        toc = next(elem for elem in publication.iter(f"{{{XHTML}}}nav") if "toc" in elem.attrib.values())
        listing = toc.find(f"{{{XHTML}}}ol")
        if listing is None:
            raise ValueError("The EPUB has no table of contents")
        items = list(listing)
        if len(items) != len(chapters):
            raise ValueError(f"Expected {len(chapters)} TOC entries, found {len(items)}")
        nest_entries(listing, items, chapters, f"{{{XHTML}}}ol")

        opf = next(n for n in names if n.endswith(".opf"))
        package = ET.fromstring(original.read(opf))
        manifest = package.find(f"{{{OPF}}}manifest")
        spine = package.find(f"{{{OPF}}}spine")
        if manifest is None or spine is None:
            raise ValueError("The EPUB has no manifest or spine")
        prefix = dirname(opf)
        for i, (name, path) in enumerate(attachments.items()):
            url = "attachments/" + name
            ET.SubElement(manifest, f"{{{OPF}}}item", {
                "id": f"attachment-{i}", "href": url,
                "media-type": mimetypes.guess_type(path.name)[0] or "application/octet-stream",
            })
            names.add(join(prefix, url))
        manifest_by_id = {item.attrib["id"]: item.attrib["href"] for item in manifest}
        spine_pages = [join(prefix, manifest_by_id[item.attrib["idref"]]) for item in spine]
        if len(spine_pages) < len(chapters):
            raise ValueError("Some chapters are missing from the EPUB spine")
        for path in spine_pages:
            body = pages[path].find(f"{{{XHTML}}}body")
            if body is None or not ("".join(body.itertext()).strip() or len(body)):
                raise ValueError(f"Empty EPUB body: {path}")

        anchors = {name: {elem.get("id") for elem in page.iter() if elem.get("id")} for name, page in pages.items()}
        for name, page in pages.items():
            for element in page.iter():
                for attribute in ("href", "src"):
                    href = element.get(attribute)
                    if not href:
                        continue
                    url = urlsplit(href)
                    if url.scheme or url.netloc:
                        continue
                    target = normpath(join(dirname(name), unquote(url.path))) if url.path else name
                    if target not in names or (target in anchors and url.fragment and unquote(url.fragment) not in anchors[target]):
                        raise ValueError(f"Broken EPUB reference in {name}: {href}")

        changed = {nav: publication, opf: package}
        ncx = next((n for n in names if n.endswith(".ncx")), None)
        if ncx:
            tree = ET.fromstring(original.read(ncx))
            nav_map = tree.find(f"{{{NCX}}}navMap")
            if nav_map is not None and len(nav_map) == len(chapters):
                nest_entries(nav_map, list(nav_map), chapters, None)
                changed[ncx] = tree
        with ZipFile(output, "w", ZIP_DEFLATED) as result:
            for item in original.infolist():
                data = original.read(item)
                if item.filename in changed:
                    root = changed[item.filename]
                    ET.register_namespace("", root.tag.split("}")[0][1:])
                    ET.register_namespace("epub", "http://www.idpf.org/2007/ops")
                    ET.register_namespace("dc", "http://purl.org/dc/elements/1.1/")
                    data = ET.tostring(root, encoding="utf-8", xml_declaration=True)
                result.writestr(item, data)
            for name, path in attachments.items():
                result.write(path, join(prefix, "attachments", name))
    return len(spine_pages)


def main():
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument("src", type=Path)
    parser.add_argument("-o", "--output", type=Path)
    parser.add_argument("--title")
    parser.add_argument("--author", default="")
    args = parser.parse_args()
    root = args.src.resolve()
    output = args.output.resolve() if args.output else root.with_suffix(".epub")
    with tempfile.TemporaryDirectory(prefix="gitbook2epub-") as directory:
        temp = Path(directory)
        assets = temp / "assets"
        assets.mkdir()
        version, chapters = make_chapters(root)
        attachments = rewrite_chapters(root, chapters, assets)
        document = {"pandoc-api-version": version, "meta": {},
                    "blocks": [block for chapter in chapters for block in chapter.blocks]}
        intermediate = temp / "pandoc.epub"
        subprocess.run(
            ["pandoc", "-f", "json", "-t", "epub3", "-o", str(intermediate),
             f"--metadata=title:{args.title or chapters[0].title}", f"--metadata=author:{args.author}",
             "--toc", "--toc-depth=2", "--split-level=2"],
            input=json.dumps(document, ensure_ascii=False).encode(), cwd=assets, check=True,
        )
        checked = temp / "checked.epub"
        spine_count = validate_publication(intermediate, checked, chapters, attachments)
        shutil.copyfile(checked, output)
        print(f"{output} ({len(chapters)} chapters, {spine_count} spine entries)")


if __name__ == "__main__":
    main()
