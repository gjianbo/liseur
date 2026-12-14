'use strict';

/* ------------------------------------------------------------------ *
 * 一本假书
 * ------------------------------------------------------------------ */

const CHAPTERS = [
  {
    title: '第一章 · 潮汐与钟表',
    html: `
      <p>港口的钟比城里的慢七分钟。没有人说得清这七分钟是从哪一年开始欠下的，也许是换过三次钟摆之后，也许是蒸汽船停航的那个夏天。守灯人只认一件事：船进港的时候，钟声要压过汽笛。</p>
      <p>我把这件事讲给做钟表修复的朋友听，他笑，说所有的钟都在撒谎，区别只是撒得慢一点还是快一点。游丝一受热就伸长，一伸长就慢下来，海岛上的夏天足够让一只好好的怀表每天慢掉十秒。</p>
      <h2>误差是可以被爱的</h2>
      <p>于是有了「日差」这个词。修表的人不追求零误差，只追求一个稳定的数：如果每天都慢十秒，那它就是一个诚实的钟，你只要记得每天拨快十秒。真正让人恼火的是一会儿慢八秒一会儿慢十二秒的表——你不能信任它的错误。</p>
      <p class="quote">钟表量的是时间，潮水量的是等待。两样东西都不准，但都值得记录。</p>
      <p>后来我在灯塔的抽屉里找到一本册子，封面写着「潮时记」。每一页只有两行字：一行写涨潮的钟点，一行写当天的钟差。八十年，一天没断。</p>
    `,
  },
  {
    title: '第二章 · 折叠的形状',
    html: `
      <p>纸是有记忆的。对折过一次的地方，第二次会顺着原来的痕弯下去；对折过一百次的地方，你一松手它就自己合上。装订厂的老师傅把这道痕叫「脊」，脊一旦形成，书就再也不能平摊了。</p>
      <h2>折痕里的角度</h2>
      <p>电子屏幕没有脊。它把「翻」这个动作拆成了两种：一种是滚动，内容在固定的窗口里滑过去；一种是分页，一屏换一屏。前者像流水，后者像翻牌。仿真书想要的是第三种：让内容自己弯起来，把纸的物理性借给玻璃。</p>
      <p>这件事在工程上并不浪漫。一条折痕要算三段几何——平的部分、卷起来的部分、被卷起的部分压在下面的阴影。手指每移动一像素，这三段都要重算一次，还要在十六毫秒之内画完。</p>
      <p class="quote">一个好的动效不是让人觉得厉害，是让人不去注意它。</p>
      <p>所以你会看到两种妥协：一种是把翻页做成滑动的贴纸，便宜、稳定、没有灵魂；另一种是把纸卷真的算出来，代价是低端机上掉帧。</p>
    `,
  },
  {
    title: '第三章 · 页边',
    html: `
      <p>我习惯在页边写字。不是批注，是记账：读到哪里想到什么，写一个只有自己懂的字。多年以后翻开，那些字比正文更可靠——它们记录的不是书，是当时的我。</p>
      <p>所以「记下一个位置」这件事，比看上去重要得多。它是读者和书之间唯一的合同：下次回来，你要还在那儿。</p>
      <pre>const page = { chapter: 7, offset: 0.62 };
// 位置不是页码，而是「第几章 + 章内位置」
location = anchor(page);</pre>
      <p>位置这件事，电子书做得比纸书好，也比纸书难。纸书的第 37 页是唯一的；电子书的「第 37 页」取决于字号、行距、屏幕宽度。</p>
      <p>所以真正的进度不是页码，是锚点：它在哪一段、那一段的百分之几。字号一变，页码全乱，锚点还在原地。</p>
    `,
  },
];

/* ------------------------------------------------------------------ *
 * 主题
 * ------------------------------------------------------------------ */

const THEMES = {
  paper: { name: '纸白', light: true,  bg: '#ffffff', ink: '#1a1a1a', strong: '#111111', dim: '#6d6d6d', hair: 'rgba(0,0,0,.08)', track: 'rgba(0,0,0,.16)', rule: '#cfcfcf', code: '#f2f2f2' },
  sepia: { name: '米黄', light: true,  bg: '#faf5eb', ink: '#2b2520', strong: '#1f1a16', dim: '#7a6e60', hair: 'rgba(43,37,32,.09)', track: 'rgba(43,37,32,.18)', rule: '#d8cab3', code: '#f1e9d9' },
  dark:  { name: '深色', light: false, bg: '#1f1f1f', ink: '#cecece', strong: '#e6e6e6', dim: '#8a8a8a', hair: 'rgba(255,255,255,.055)', track: 'rgba(255,255,255,.16)', rule: '#3d3d3d', code: '#2a2a2a' },
  sage:  { name: '墨绿', light: true,  bg: '#dff2df', ink: '#1e3520', strong: '#16281a', dim: '#5c7160', hair: 'rgba(30,53,32,.09)', track: 'rgba(30,53,32,.18)', rule: '#b6d3b7', code: '#d2e8d3' },
};

const DEFAULTS = {
  theme: 'dark',
  brightness: 100,
  fontSize: 17,
  lineHeight: 1.72,
  align: 'left',
  hyphens: false,
  weight: 400,
  letter: 0,
  word: 0,
  para: 1,
  marginX: 22,
  marginTop: 16,
  marginBottom: 28,
  indent: true,
  codeWrap: false,
  hideTitle: false,
  pageTurn: 'lift',
  autoScroll: 0,
  keepScreenOn: false,
  volumeKeys: true,
  recap: true,
  footer: { title: true, count: true, book: true, chapter: false, slider: true },
};

const prefs = JSON.parse(JSON.stringify(DEFAULTS));

let chapterIndex = 0;
let sheetOpen = null;
let tab = 'look';
let showCut = false;
let autoTimer = 0;

const $ = id => document.getElementById(id);
const phone = $('phone');
const viewport = $('viewport');
const footer = $('footer');

/* ------------------------------------------------------------------ *
 * 保留 / 裁掉
 * ------------------------------------------------------------------ */

const KEEP = [
  ['排版', '行距、对齐、断字', 3, '和 EPUB 同一批键，MD 的 CSS 认这些'],
  ['排版', '字重、字距、词距、段距', 4, '细排版全部生效'],
  ['排版', '预览卡 + 已自定义', 1, '改完立刻在卡里看见'],
  ['布局', '左右边距、上边距、下边距', 3, 'MdTypography 一直在读，只是没人能改'],
  ['进度', '底栏显示哪些字段', 1, '把 EPUB 的三槽位换成直接勾选'],
  ['行为', '翻页：掀起 / 滑动 / 无', 1, '翻的是章，不是页'],
  ['行为', '自动滚动速度', 1, 'MD 已有自动滚动，速度该和 EPUB 共用'],
  ['行为', '屏幕常亮', 1, '一行 Window flag'],
  ['行为', '音量键翻章', 1, '和底栏 ⏮⏭ 是同一个动作'],
  ['行为', '选择工具栏、本章回顾', 2, '本来就在共用设置，只是位置不对'],
];

const CUT = [
  ['布局', '竖排边距、同步竖排', 2, 'MD 没有竖排'],
  ['布局', '分栏', 1, '单列滚动；EPUB 本来也按 scrolling 自动隐藏'],
  ['进度', '页脚「左 / 中 / 右」三槽位', 3, 'MD 底栏只有两行，没有三个槽'],
  ['进度', '跳到页、跳到百分比', 1, '用底部滑杆就够'],
  ['行为', '边缘滑动调亮度', 1, '和横向翻章抢手势，会让代码块滑不动'],
  ['行为', '方向锁定', 1, 'MD 只有一种布局，锁了没区别'],
  ['本书', '本书排版独立', 1, 'MD 没有 per-book 覆盖这层存储'],
  ['本书', '清除翻译缓存', 1, 'MD 不缓存译文'],
];

const MD_ONLY = [
  ['排版', '首行缩进 2 字符', 1, 'EPUB 靠书自己的 CSS，MD 的 HTML 是我们生成的，只能给开关'],
  ['排版', '代码块：横向滚动 / 自动换行', 1, '现在固定横滚（pre{overflow-x:auto}），手机上一行命令要搓半天'],
  ['排版', '隐藏正文开头的章节标题', 1, '每章 md 的 # 标题会渲染成大 H1，和底栏重复'],
];

/* ------------------------------------------------------------------ *
 * 主题与排版
 * ------------------------------------------------------------------ */

function applyTheme() {
  const t = THEMES[prefs.theme];
  const s = phone.style;
  s.setProperty('--bg', t.bg);
  s.setProperty('--ink', t.ink);
  s.setProperty('--ink-strong', t.strong);
  s.setProperty('--ink-dim', t.dim);
  s.setProperty('--hair', t.hair);
  s.setProperty('--track', t.track);
  s.setProperty('--rule', t.rule);
  s.setProperty('--code-bg', t.code);
  phone.classList.toggle('light', !!t.light);
  viewport.style.filter = prefs.brightness === 100 ? 'none' : `brightness(${prefs.brightness / 100})`;
}

function applyTypography(el) {
  const page = el || $('page');
  if (!page) return;
  page.style.fontSize = prefs.fontSize + 'px';
  page.style.lineHeight = String(prefs.lineHeight);
  page.style.textAlign = prefs.align;
  page.style.fontWeight = String(prefs.weight);
  page.style.letterSpacing = prefs.letter.toFixed(3) + 'em';
  page.style.wordSpacing = prefs.word.toFixed(3) + 'em';
  page.style.hyphens = prefs.hyphens ? 'auto' : 'manual';
  page.style.padding = `${prefs.marginTop}px ${prefs.marginX}px ${prefs.marginBottom}px`;
  page.querySelectorAll('p').forEach(p => {
    p.style.marginBottom = prefs.para.toFixed(2) + 'em';
    p.style.textIndent = prefs.indent && !p.classList.contains('quote') ? '2em' : '0';
  });
  page.querySelectorAll('pre').forEach(pre => {
    pre.style.whiteSpace = prefs.codeWrap ? 'pre-wrap' : 'pre';
    pre.style.overflowX = prefs.codeWrap ? 'hidden' : 'auto';
  });
  // 章节标题和底栏重复，可以关掉正文开头那一行
  const firstHeading = page.querySelector('h2');
  if (firstHeading) firstHeading.style.display = prefs.hideTitle ? 'none' : '';
}

function renderChapter() {
  const page = document.createElement('div');
  page.className = 'page';
  page.id = 'page';
  page.innerHTML = CHAPTERS[chapterIndex].html;
  const old = $('page');
  if (old) old.replaceWith(page); else viewport.appendChild(page);
  page.scrollTop = 0;
  applyTypography(page);
  renderFooter();
}

/* ------------------------------------------------------------------ *
 * 底栏
 * ------------------------------------------------------------------ */

function footerRowsHtml() {
  const f = prefs.footer;
  const chapter = CHAPTERS[chapterIndex];
  const rows = [];

  const first = [];
  if (f.title) first.push(`<span class="ftitle">${chapter.title}</span>`);
  if (f.count) first.push(`<span class="fmeta">第 ${chapterIndex + 1} 章，共 ${CHAPTERS.length} 章</span>`);
  if (f.book) first.push(`<span class="fmeta">${Math.round(((chapterIndex + 0.32) / CHAPTERS.length) * 100)}%</span>`);
  if (first.length) rows.push(`<div class="frow">${first.join('')}</div>`);

  if (f.slider) {
    const pct = f.chapter ? '<span class="fmeta">32%</span>' : '';
    rows.push(`
      <div class="frow fseek">
        <button class="ico" title="上一章" data-turn="-1">
          <svg viewBox="0 0 24 24" width="18" height="18" fill="none" stroke="currentColor" stroke-width="1.7" stroke-linejoin="round"><path d="M18 6v12L8 12z" fill="currentColor"/><path d="M6 6v12"/></svg>
        </button>
        <div class="ftrack"><div class="fill"></div><div class="knob"></div></div>
        <button class="ico" title="下一章" data-turn="1">
          <svg viewBox="0 0 24 24" width="18" height="18" fill="none" stroke="currentColor" stroke-width="1.7" stroke-linejoin="round"><path d="M6 6v12l10-6z" fill="currentColor"/><path d="M18 6v12"/></svg>
        </button>
        ${pct}
      </div>`);
  } else if (f.chapter) {
    rows.push(`<div class="frow"><span class="fmeta">本章 32%</span></div>`);
  }

  return rows.join('');
}

function renderFooter() {
  footer.innerHTML = footerRowsHtml();
  footer.querySelectorAll('[data-turn]').forEach(btn => {
    btn.addEventListener('click', () => turn(Number(btn.dataset.turn) > 0));
  });
  const mirror = $('footPrev');
  if (mirror) mirror.innerHTML = footerRowsHtml();
}

/* ------------------------------------------------------------------ *
 * 翻章
 * ------------------------------------------------------------------ */

const reduceMotion = window.matchMedia('(prefers-reduced-motion: reduce)').matches;

function turn(forward) {
  const target = chapterIndex + (forward ? 1 : -1);
  if (target < 0 || target >= CHAPTERS.length) return;

  const motion = reduceMotion ? 'none' : prefs.pageTurn;
  if (motion === 'none') {
    chapterIndex = target;
    renderChapter();
    return;
  }

  const outgoing = $('page');
  if (!outgoing) return;
  outgoing.classList.add('outgoing');

  const incoming = document.createElement('div');
  incoming.className = 'page incoming';
  incoming.innerHTML = CHAPTERS[target].html;
  applyTypography(incoming);
  incoming.style.transform = motion === 'slide' ? `translateX(${forward ? 100 : -100}%)` : 'translateX(0)';
  viewport.appendChild(incoming);
  void incoming.offsetWidth;

  const ms = motion === 'slide' ? 340 : 420;
  const ease = 'cubic-bezier(.32,.72,0,1)';
  outgoing.style.transition = `transform ${ms}ms ${ease}`;
  incoming.style.transition = motion === 'slide' ? `transform ${ms}ms ${ease}` : 'none';
  outgoing.style.transform = `translateX(${forward ? -100 : 100}%)`;
  if (motion === 'slide') incoming.style.transform = 'translateX(0)';

  setTimeout(() => {
    outgoing.remove();
    incoming.className = 'page';
    incoming.id = 'page';
    incoming.style.cssText = '';
    chapterIndex = target;
    incoming.scrollTop = 0;
    applyTypography(incoming);
    renderFooter();
  }, ms + 20);
}

let dragFrom = null;

viewport.addEventListener('pointerdown', e => {
  if (sheetOpen) return;
  dragFrom = { x: e.clientX, y: e.clientY };
  stopAutoScroll();
});

viewport.addEventListener('pointerup', e => {
  if (!dragFrom) return;
  const dx = e.clientX - dragFrom.x;
  const dy = e.clientY - dragFrom.y;
  dragFrom = null;
  if (Math.abs(dx) < 56 || Math.abs(dy) > 56) return;
  if (Math.abs(dx) < Math.abs(dy) * 1.5) return;
  turn(dx < 0);
});

/* ------------------------------------------------------------------ *
 * 首层：阅读外观
 * ------------------------------------------------------------------ */

function lookHtml() {
  const themes = Object.entries(THEMES).map(([key, t]) =>
    `<button class="${prefs.theme === key ? 'on' : ''}" data-theme="${key}" style="background:${t.bg};color:${t.ink}">${t.name}</button>`
  ).join('');
  return `
    <div class="group">
      <div class="g-label">字号</div>
      <div class="slider">
        <input type="range" min="14" max="26" step="1" value="${prefs.fontSize}" data-range="fontSize">
        <span class="val">${prefs.fontSize}</span>
      </div>
    </div>
    <div class="group">
      <div class="g-label">主题</div>
      <div class="seg">${themes}</div>
    </div>
    <div class="group">
      <div class="g-label">亮度</div>
      <div class="slider">
        <input type="range" min="35" max="100" step="1" value="${prefs.brightness}" data-range="brightness">
        <span class="val">${prefs.brightness}%</span>
      </div>
    </div>
    <p class="g-note">字体、对齐、边距这些在旁边的页签里 —— 一个面板到底，不再有第二层。</p>`;
}

function bindLook(body) {
  body.querySelectorAll('[data-theme]').forEach(b => {
    b.addEventListener('click', () => {
      prefs.theme = b.dataset.theme;
      applyTheme();
      renderBody();
    });
  });
  body.querySelectorAll('[data-range]').forEach(input => {
    input.addEventListener('input', () => {
      const key = input.dataset.range;
      prefs[key] = Number(input.value);
      input.parentElement.querySelector('.val').textContent =
        key === 'fontSize' ? String(prefs[key]) : prefs[key] + '%';
      applyTheme();
      applyTypography();
      const size = document.getElementById('quickSize');
      if (size) size.textContent = String(prefs.fontSize);
    });
  });
}

/* ------------------------------------------------------------------ *
 * 高级面板
 * ------------------------------------------------------------------ */

const TABS = [
  ['look', '外观'],
  ['typo', '排版'],
  ['layout', '布局'],
  ['progress', '进度'],
  ['behaviour', '行为'],
];

const TITLES = {
  indent: '首行缩进',
  codeWrap: '代码块',
  hideTitle: '章节标题',
  lineHeight: '行距',
  align: '对齐',
  hyphens: '断字',
  weight: '字重',
  pageTurn: '翻页',
  autoScroll: '自动滚动速度',
  letter: '字距',
  word: '词距',
  para: '段距',
  marginX: '左右边距',
  marginTop: '上边距',
  marginBottom: '下边距',
};

function renderTabs() {
  const items = TABS.map(([key, label]) =>
    `<button class="tab${tab === key ? ' on' : ''}" data-tab="${key}">${label}</button>`);
  if (showCut) items.push('<button class="tab gone" data-tab="book">本书</button>');
  $('tabs').innerHTML = items.join('');
  $('tabs').querySelectorAll('[data-tab]').forEach(b => {
    b.addEventListener('click', () => {
      tab = b.dataset.tab;
      renderTabs();
      renderBody();
    });
  });
}

function segGroup(key, options, note) {
  const buttons = options.map(([value, text]) =>
    `<button class="${String(prefs[key]) === String(value) ? 'on' : ''}" data-seg="${key}" data-value="${String(value)}">${text}</button>`
  ).join('');
  return `<div class="group">
      <div class="g-label">${TITLES[key] || key}</div>
      <div class="seg">${buttons}</div>
      ${note ? `<p class="g-note">${note}</p>` : ''}
    </div>`;
}

function numGroup(key, min, max, stepValue, format, note) {
  return `<div class="group">
      <div class="g-label">${TITLES[key] || key}</div>
      <div class="slider">
        <input type="range" min="${min}" max="${max}" step="${stepValue}" value="${prefs[key]}" data-num="${key}">
        <span class="val">${format(prefs[key])}</span>
      </div>
      ${note ? `<p class="g-note">${note}</p>` : ''}
    </div>`;
}

function switchGroup(key, title, note) {
  return `<div class="switch-row${prefs[key] ? ' on' : ''}" data-switch="${key}">
      <div class="txt"><b>${title}</b>${note ? `<span>${note}</span>` : ''}</div>
      <div class="sw"></div>
    </div>`;
}

function cutRows(rows) {
  if (!showCut) return '';
  return rows.map(([title, why]) =>
    `<div class="cut-row"><span class="x">✕</span><span><b>${title}</b><span>${why}</span></span></div>`
  ).join('') + '<p class="cut-note">↑ 这些在 MD 里没有对应物，所以不出现（不管开关关着的时候）。</p>';
}

function renderBody() {
  const body = $('setBody');

  if (tab === 'look') {
    body.innerHTML = lookHtml();
    bindLook(body);
    return;
  }

  if (tab === 'typo') {
    body.innerHTML = `
      <div class="preview">
        <div class="ph"><span>预览</span><span class="own"><i></i>已自定义</span></div>
        <div class="pb" id="previewText">
          <p>同一页她已经读了三遍，每读一遍，房间便仿佛又暗了一分。</p>
          <p>外面有人正唤着一条无意回来的狗，而她还是翻过了这一页。</p>
        </div>
      </div>
      <div class="g-note" style="margin:4px 0 0">下面三项 EPUB 没有，是 Markdown 自己的</div>
      ${segGroup('indent', [[true, '首行缩进 2 字符'], [false, '不缩进']], '中文正文的排版惯例，和段间距二选一')}
      ${segGroup('codeWrap', [[false, '代码横向滚动'], [true, '代码自动换行']], '第三章有段代码，切一下就能看出区别')}
      ${segGroup('hideTitle', [[false, '显示章节标题'], [true, '隐藏章节标题']], '底栏已经有章节名，正文开头这行是重复的')}
      <div class="g-note" style="margin:10px 0 0">以下是从 EPUB 那套继承过来的</div>
      ${segGroup('lineHeight', [[1.45, '紧凑'], [1.72, '默认'], [2.0, '宽松']])}
      ${segGroup('align', [['left', '左对齐'], ['justify', '两端'], ['center', '居中']])}
      ${segGroup('hyphens', [[false, '关'], [true, '开']], '只对外文生效，中文没有断字这回事')}
      ${segGroup('weight', [[400, '常规'], [500, '中粗'], [600, '加粗']])}
      ${numGroup('letter', -0.02, 0.08, 0.005, v => Number(v).toFixed(3))}
      ${numGroup('word', 0, 0.2, 0.01, v => Number(v).toFixed(2))}
      ${numGroup('para', 0.2, 2, 0.05, v => Number(v).toFixed(2))}
      ${cutRows([['固定版式提示', 'MD 的 HTML 是我们自己生成的，永远是可重排的']])}`;
    renderPreview();
  }

  if (tab === 'layout') {
    body.innerHTML = `
      ${numGroup('marginX', 8, 44, 1, v => v + 'dp')}
      ${numGroup('marginTop', 0, 40, 1, v => v + 'dp')}
      ${numGroup('marginBottom', 0, 48, 1, v => v + 'dp')}
      ${cutRows([
        ['竖排边距、同步竖排', 'MD 没有竖排'],
        ['分栏', '单列滚动；EPUB 本来也按 scrolling 自动隐藏'],
      ])}`;
  }

  if (tab === 'progress') {
    const f = prefs.footer;
    const rows = [
      ['title', '章节标题', '底栏第一行左边'],
      ['count', '第 x 章，共 y 章', '跨章的位置感'],
      ['book', '本书百分比', '整本书读到哪了'],
      ['slider', '底部滑杆', '长章主要靠它跳'],
      ['chapter', '本章百分比', '和滑杆位置是同一个信息'],
    ].map(([key, title, note]) => `
      <div class="field-row${f[key] ? ' on' : ''}" data-field="${key}">
        <div class="txt">${title}<em>${note}</em></div>
        <div class="box">${f[key] ? '✓' : ''}</div>
      </div>`).join('');
    body.innerHTML = `
      <p class="g-note">EPUB 的「页脚」是左/中/右三个槽位；MD 的底栏只有两行，所以换成直接勾选字段。勾掉试试，下面这条立刻变。</p>
      <div class="foot-prev"><div class="inner" id="footPrev">${footerRowsHtml()}</div></div>
      ${rows}
      ${cutRows([
        ['页脚的三个槽位', '底栏只有两行，没有左/中/右之分'],
        ['跳到页、跳到百分比', '用底部滑杆就够'],
      ])}`;
  }

  if (tab === 'behaviour') {
    body.innerHTML = `
      ${segGroup('pageTurn', [['lift', '掀起'], ['slide', '滑动'], ['none', '无']], '在正文上左右拖，就是换下一章')}
      ${segGroup('autoScroll', [[0, '关'], [2, '慢'], [4, '中'], [8, '快']], '和 EPUB 共用同一个速度值')}
      ${switchGroup('keepScreenOn', '屏幕常亮', '自动滚动时尤其需要')}
      ${switchGroup('volumeKeys', '音量键翻章', '和底栏的 ⏮⏭ 是同一个动作')}
      ${switchGroup('recap', '本章回顾', '现在藏在「更多」里，应该在这里')}
      <div class="switch-row" id="selBar">
        <div class="txt"><b>选择工具栏</b><span>和 EPUB 共用同一份布局</span></div>
        <span class="fmeta">›</span>
      </div>
      ${cutRows([
        ['边缘滑动调亮度', '和横向翻章抢手势，会让代码块滑不动'],
        ['方向锁定', 'MD 只有一种布局，锁了没区别'],
      ])}`;
  }

  if (tab === 'book') {
    body.innerHTML = `
      <p class="g-note">「本书」在 EPUB 里是 per-book 覆盖（这本书单独用一套排版）+ 清除翻译缓存。MD 两样都没有对应物，所以整页签不存在。</p>
      <div class="cut-row"><span class="x">✕</span><span><b>本书排版独立</b><span>MD 没有 per-book 覆盖这层存储</span></span></div>
      <div class="cut-row"><span class="x">✕</span><span><b>清除翻译缓存</b><span>MD 不缓存译文</span></span></div>`;
  }

  bindAdv(body);
}

function renderPreview() {
  const el = $('previewText');
  if (!el) return;
  el.style.fontSize = Math.round(prefs.fontSize * 0.88) + 'px';
  el.style.lineHeight = String(prefs.lineHeight);
  el.style.textAlign = prefs.align;
  el.style.fontWeight = String(prefs.weight);
  el.style.letterSpacing = prefs.letter.toFixed(3) + 'em';
  el.style.wordSpacing = prefs.word.toFixed(3) + 'em';
  el.style.hyphens = prefs.hyphens ? 'auto' : 'manual';
  el.querySelectorAll('p').forEach(p => {
    p.style.marginBottom = prefs.para.toFixed(2) + 'em';
    p.style.textIndent = prefs.indent ? '2em' : '0';
  });
}

function bindAdv(body) {
  body.querySelectorAll('[data-seg]').forEach(btn => {
    btn.addEventListener('click', () => {
      const key = btn.dataset.seg;
      const raw = btn.dataset.value;
      if (raw === 'true' || raw === 'false') prefs[key] = raw === 'true';
      else if (raw === 'left' || raw === 'justify' || raw === 'center' ||
               raw === 'lift' || raw === 'slide' || raw === 'none') prefs[key] = raw;
      else prefs[key] = Number(raw);

      renderBody();
      if (key === 'autoScroll') startAutoScroll();
      if (!['pageTurn', 'autoScroll'].includes(key)) {
        applyTypography();
        renderPreview();
      }
    });
  });

  body.querySelectorAll('[data-num]').forEach(input => {
    input.addEventListener('input', () => {
      const key = input.dataset.num;
      prefs[key] = Number(input.value);
      const val = input.parentElement.querySelector('.val');
      val.textContent = key === 'letter' || key === 'word' || key === 'para'
        ? Number(prefs[key]).toFixed(key === 'letter' ? 3 : 2)
        : prefs[key] + 'dp';
      applyTypography();
      renderPreview();
    });
  });

  body.querySelectorAll('[data-switch]').forEach(row => {
    row.addEventListener('click', () => {
      prefs[row.dataset.switch] = !prefs[row.dataset.switch];
      renderBody();
    });
  });

  body.querySelectorAll('[data-field]').forEach(row => {
    row.addEventListener('click', () => {
      prefs.footer[row.dataset.field] = !prefs.footer[row.dataset.field];
      renderBody();
      renderFooter();
    });
  });

  const sel = $('selBar');
  if (sel) sel.addEventListener('click', () => flash('「选择工具栏」是另一个面板'));
}

/* ------------------------------------------------------------------ *
 * 自动滚动
 * ------------------------------------------------------------------ */

function startAutoScroll() {
  stopAutoScroll();
  if (!prefs.autoScroll) return;
  const step = prefs.autoScroll / 6;
  autoTimer = setInterval(() => {
    const page = $('page');
    if (!page || sheetOpen) return;
    page.scrollTop += step;
  }, 40);
}

function stopAutoScroll() {
  if (autoTimer) { clearInterval(autoTimer); autoTimer = 0; }
}

/* ------------------------------------------------------------------ *
 * 开关面板
 * ------------------------------------------------------------------ */

/* ------------------------------------------------------------------ *
 * 常驻常用条：字号 / 行距 / 边距
 * ------------------------------------------------------------------ */

const LINE_STEPS = [[1.45, '紧'], [1.72, '中'], [2.0, '松']];
const MARGIN_STEPS = [[12, '窄'], [22, '中'], [34, '宽']];

function renderQuick() {
  const lineOn = LINE_STEPS.findIndex(([v]) => Math.abs(v - prefs.lineHeight) < 0.01);
  const marginOn = MARGIN_STEPS.findIndex(([v]) => v === prefs.marginX);
  $('quick').innerHTML = `
    <div class="q">
      <span class="qlabel">字号</span>
      <button class="step" data-step="-1">−</button>
      <span class="num" id="quickSize">${prefs.fontSize}</span>
      <button class="step" data-step="1">＋</button>
    </div>
    <div class="q">
      <span class="qlabel">行距</span>
      <div class="seg">${LINE_STEPS.map(([v, t], i) =>
        `<button class="${i === lineOn ? 'on' : ''}" data-quick-line="${v}">${t}</button>`).join('')}</div>
    </div>
    <div class="q">
      <span class="qlabel">边距</span>
      <div class="seg">${MARGIN_STEPS.map(([v, t], i) =>
        `<button class="${i === marginOn ? 'on' : ''}" data-quick-margin="${v}">${t}</button>`).join('')}</div>
    </div>`;

  $('quick').querySelectorAll('[data-step]').forEach(b => {
    b.addEventListener('click', () => {
      const next = Math.min(26, Math.max(14, prefs.fontSize + Number(b.dataset.step)));
      if (next === prefs.fontSize) return;
      prefs.fontSize = next;
      applyTypography();
      $('quickSize').textContent = String(next);
      if (tab === 'look' || tab === 'typo') renderBody();
    });
  });
  $('quick').querySelectorAll('[data-quick-line]').forEach(b => {
    b.addEventListener('click', () => {
      prefs.lineHeight = Number(b.dataset.quickLine);
      applyTypography();
      renderQuick();
      if (tab === 'typo') renderBody();
    });
  });
  $('quick').querySelectorAll('[data-quick-margin]').forEach(b => {
    b.addEventListener('click', () => {
      prefs.marginX = Number(b.dataset.quickMargin);
      applyTypography();
      renderQuick();
      if (tab === 'layout') renderBody();
    });
  });
}

function openSheet(which) {
  stopAutoScroll();
  sheetOpen = which;
  $('scrim').classList.add('on');
  $('sheetSet').classList.toggle('open', which === 'set');
  $('sheetMore').classList.toggle('open', which === 'more');
  if (which === 'set') { renderTabs(); renderQuick(); renderBody(); }
  if (which === 'more') renderMore();
}

function closeSheet() {
  sheetOpen = null;
  $('scrim').classList.remove('on');
  $('sheetSet').classList.remove('open');
  $('sheetMore').classList.remove('open');
  startAutoScroll();
}

function renderMore() {
  const row = (key, title, note) => `
    <div class="field-row" data-more="${key}">
      <div class="txt">${title}<em>${note}</em></div>
      <span class="fmeta">›</span>
    </div>`;
  $('moreBody').innerHTML = `
    ${row('search', '搜索本书', '在全部章节里找词')}
    ${row('info', '书籍信息', '标题、章节数、来源')}
    ${row('appearance', '阅读外观', '字号、主题、亮度，以及高级')}
    <p class="g-note">「自动滚动」和「本章回顾」已经搬进 <b>高级 → 行为</b>，这里不再重复 —— 这就是合用一个面板的效果。</p>`;
  $('moreBody').querySelectorAll('[data-more]').forEach(el => {
    el.addEventListener('click', () => {
      const key = el.dataset.more;
      if (key === 'appearance') { tab = 'look'; openSheet('set'); return; }
      if (key === 'search') flash('搜索面板在原型里没有做');
      if (key === 'info') flash('书籍信息在原型里没有做');
    });
  });
}

$('btnAa').addEventListener('click', () => openSheet('set'));
$('btnMore').addEventListener('click', () => openSheet('more'));
$('btnSearch').addEventListener('click', () => flash('搜索面板在原型里没有做'));
$('btnToc').addEventListener('click', () => flash('目录面板在原型里没有做'));
$('btnBack').addEventListener('click', () => flash('原型里没有书库可回'));
$('scrim').addEventListener('click', closeSheet);
document.querySelectorAll('[data-close]').forEach(b => b.addEventListener('click', closeSheet));

$('btnReset').addEventListener('click', () => {
  const keep = { theme: prefs.theme, brightness: prefs.brightness };
  Object.assign(prefs, JSON.parse(JSON.stringify(DEFAULTS)), keep);
  applyTheme();
  applyTypography();
  renderFooter();
  renderTabs();
  renderBody();
  flash('这一段已重置');
});

/* ------------------------------------------------------------------ *
 * 侧栏
 * ------------------------------------------------------------------ */

function renderPanel() {
  $('statKeep').textContent = String(KEEP.reduce((n, r) => n + r[2], 0));
  $('statCut').textContent = String(CUT.reduce((n, r) => n + r[2], 0));

  $('listKeep').innerHTML = KEEP.map(([where, what, count, why]) =>
    `<li><span class="k">✓</span><span><b>${what}</b><span class="why">${where} · ${why}</span></span><span class="n">${count}</span></li>`
  ).join('');

  $('statNew').textContent = String(MD_ONLY.reduce((n, r) => n + r[2], 0));
  $('listNew').innerHTML = MD_ONLY.map(([where, what, count, why]) =>
    `<li class="new"><span class="k">+</span><span><b>${what}</b><span class="why">${where} · ${why}</span></span><span class="n">${count}</span></li>`
  ).join('');

  $('listCut').innerHTML = CUT.map(([where, what, count, why]) =>
    `<li class="cut"><span class="k">✕</span><span><b>${what}</b><span class="why">${where} · ${why}</span></span><span class="n">${count}</span></li>`
  ).join('');
}

$('toggleCut').addEventListener('click', () => {
  showCut = !showCut;
  $('toggleCut').classList.toggle('on', showCut);
  if (sheetOpen === 'adv') { renderTabs(); renderBody(); }
});

/* ------------------------------------------------------------------ *
 * 小提示
 * ------------------------------------------------------------------ */

let flashTimer = 0;

function flash(text) {
  let el = $('flash');
  if (!el) {
    el = document.createElement('div');
    el.id = 'flash';
    el.style.cssText = 'position:absolute;left:50%;bottom:110px;transform:translateX(-50%);' +
      'padding:9px 15px;border-radius:999px;background:rgba(255,255,255,.94);color:#161616;' +
      'font-size:12px;font-weight:600;z-index:60;transition:opacity .2s ease;white-space:nowrap;pointer-events:none;';
    phone.appendChild(el);
  }
  el.textContent = text;
  el.style.opacity = '1';
  clearTimeout(flashTimer);
  flashTimer = setTimeout(() => { el.style.opacity = '0'; }, 1400);
}

/* ------------------------------------------------------------------ *
 * 起步
 * ------------------------------------------------------------------ */

applyTheme();
renderChapter();
renderPanel();

// 便利入口：index.html#adv=behaviour 直接开高级面板，index.html#aa 开外观面板，
// 再加 &cut=1 就把裁掉的项也显示出来。
const hash = new URLSearchParams(location.hash.slice(1));
if (hash.get('cut') === '1') {
  showCut = true;
  $('toggleCut').classList.add('on');
}
if (hash.has('tab')) {
  tab = hash.get('tab') || 'look';
  openSheet('set');
}
if (hash.get('adv')) {
  tab = hash.get('adv');
  openSheet('set');
}
if (hash.has('more')) openSheet('more');
if (hash.get('theme') && THEMES[hash.get('theme')]) {
  prefs.theme = hash.get('theme');
  applyTheme();
}
