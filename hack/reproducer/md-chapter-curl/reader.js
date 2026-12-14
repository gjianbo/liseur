'use strict';

/* ------------------------------------------------------------------ *
 * 一本假书
 *
 * 章节 = 一个 Markdown 文件，正文是普通排版。原型不需要真的解析
 * Markdown，只需要足够长、能滚动的正文。
 * ------------------------------------------------------------------ */

const CHAPTERS = [
  {
    title: '第一章 · 潮汐与钟表',
    blocks: [
      { type: 'p', text: '港口的钟比城里的慢七分钟。没有人说得清这七分钟是从哪一年开始欠下的，也许是换过三次钟摆之后，也许是蒸汽船停航的那个夏天。守灯人只认一件事：船进港的时候，钟声要压过汽笛。' },
      { type: 'p', text: '我把这件事讲给做钟表修复的朋友听，他笑，说所有的钟都在撒谎，区别只是撒得慢一点还是快一点。游丝一受热就伸长，一伸长就慢下来，海岛上的夏天足够让一只好好的怀表每天慢掉十秒。' },
      { type: 'h2', text: '误差是可以被爱的' },
      { type: 'p', text: '于是有了「日差」这个词。修表的人不追求零误差，只追求一个稳定的数：如果每天都慢十秒，那它就是一个诚实的钟，你只要记得每天拨快十秒。真正让人恼火的是一会儿慢八秒一会儿慢十二秒的表——你不能信任它的错误。' },
      { type: 'quote', text: '钟表量的是时间，潮水量的是等待。两样东西都不准，但都值得记录。' },
      { type: 'p', text: '后来我在灯塔的抽屉里找到一本册子，封面写着「潮时记」。每一页只有两行字：一行写涨潮的钟点，一行写当天的钟差。八十年，一天没断。' },
      { type: 'p', text: '最后一页的日期停在某个冬天。字迹比前面淡，像是握笔的手已经没有力气压住纸。那一行写的是「今日无潮，钟停」。' },
    ],
  },
  {
    title: '第二章 · 折叠的形状',
    blocks: [
      { type: 'p', text: '纸是有记忆的。对折过一次的地方，第二次会顺着原来的痕弯下去；对折过一百次的地方，你一松手它就自己合上。装订厂的老师傅把这道痕叫「脊」，脊一旦形成，书就再也不能平摊了。' },
      { type: 'h2', text: '折痕里的角度' },
      { type: 'p', text: '电子屏幕没有脊。它把「翻」这个动作拆成了两种：一种是滚动，内容在固定的窗口里滑过去；一种是分页，一屏换一屏。前者像流水，后者像翻牌。仿真书想要的是第三种：让内容自己弯起来，把纸的物理性借给玻璃。' },
      { type: 'p', text: '这件事在工程上并不浪漫。一条折痕要算三段几何——平的部分、卷起来的部分、被卷起的部分压在下面的阴影。手指每移动一像素，这三段都要重算一次，还要在十六毫秒之内画完。' },
      { type: 'p', text: '所以你会看到两种妥协：一种是把翻页做成滑动的贴纸，便宜、稳定、没有灵魂；另一种是把纸卷真的算出来，代价是低端机上掉帧。没有第三条路，除非你接受「有的设备翻不动」。' },
      { type: 'quote', text: '一个好的动效不是让人觉得厉害，是让人不去注意它。' },
      { type: 'p', text: '这也是为什么卷曲的半径要跟着手指走，而不是跟着时间走。时间驱动的动画永远在抢读者的话头；手指驱动的动画，读者不动，它就不动。' },
    ],
  },
  {
    title: '第三章 · 页边',
    blocks: [
      { type: 'p', text: '我习惯在页边写字。不是批注，是记账：读到哪里想到什么，写一个只有自己懂的字。多年以后翻开，那些字比正文更可靠——它们记录的不是书，是当时的我。' },
      { type: 'p', text: '所以「记下一个位置」这件事，比看上去重要得多。它是读者和书之间唯一的合同：下次回来，你要还在那儿。' },
      { type: 'code', text: 'const page = { chapter: 7, offset: 0.62 };\n// 位置不是页码，而是「第几章 + 章内位置」\nlocation = anchor(page);\n// 排版变了，页码会变，锚点不会\n// 换字号、换屏幕，回来还是同一行' },
      { type: 'p', text: '位置这件事，电子书做得比纸书好，也比纸书难。纸书的第 37 页是唯一的；电子书的「第 37 页」取决于字号、行距、屏幕宽度，甚至取决于今天是不是把系统字体调大了。' },
      { type: 'h2', text: '锚点' },
      { type: 'p', text: '所以真正的进度不是页码，是锚点：它在哪一段、那一段的百分之几。字号一变，页码全乱，锚点还在原地。这是所有严肃阅读器都要付的账，而且没有折扣。' },
      { type: 'p', text: '麻烦的是，一旦引入「分页」，这套账就要重算一遍。页是一个会随屏幕变化的量，锚点不是。把一个稳定的锚点挂到一个不稳定的页上，短时间看不出问题，换台设备就会露出裂缝。' },
      { type: 'p', text: '这也是为什么翻页这个动作，看起来只是动画，实际上动的是数据。' },
    ],
  },
  {
    title: '第四章 · 缓慢的阅读',
    blocks: [
      { type: 'p', text: '我认识一个读得很慢的人。他读书的时候手里拿一支铅笔，读到好的地方就画一道线，画完把书合上，过一会儿再打开。我问他为什么，他说：让句子在脑子里多停一会儿。' },
      { type: 'quote', text: '快是一种能力，慢是一种选择。阅读器能做的，是不要替读者做这个选择。' },
      { type: 'p', text: '这句话我一直记着。所以我不太喜欢「智能推荐下一页」这类东西——它把犹豫也算成了浪费。犹豫是阅读的一部分，走神也是。' },
      { type: 'p', text: '一个阅读器最好的状态，是让人忘记它的存在。做不到的时候，就该往后退一步，把动作做得更笨一点、更慢一点，让读者自己决定什么时候翻过去。' },
      { type: 'h2', text: '笨一点的设计' },
      { type: 'p', text: '比如翻章。你完全可以做成一键跳到下一章，快、准、省电。但读者会有一瞬间的失落：刚才那一章是怎么结束的？他没有看到它合上的样子。' },
      { type: 'p', text: '给这一下加一个完整的翻页动作，慢半秒，就是把「结束」还给读者。这不是炫技，是礼貌。' },
    ],
  },
  {
    title: '第五章 · 书的重量',
    blocks: [
      { type: 'p', text: '电子书没有重量。这句话既是夸奖，也是抱怨。一本九百页的书压在手里，你会知道自己读了多少；一个百分比告诉不了你这件事。' },
      { type: 'p', text: '于是我给自己找了个替代：每读完一章，就把手指按在屏幕上停一秒。没有别的作用，就是想给「读完一章」这件事一个动作。' },
      { type: 'p', text: '后来这个动作被我写进了翻页里——一章到底，页面自己卷起来，像有人替你翻过去。慢，但是有重量。' },
      { type: 'quote', text: '翻过去的不该只是内容，还应该有「翻」这件事本身。' },
    ],
  },
];

/* ------------------------------------------------------------------ *
 * 主题：取自 App 里的 ReaderTheme 预设
 * ------------------------------------------------------------------ */

const THEMES = {
  paper: {
    name: '纸白', bg: '#ffffff', fg: '#1a1a1a', dim: '#6d6d6d',
    surface: '#f4f4f4', wash: 'rgba(0,0,0,.06)', track: 'rgba(0,0,0,.12)',
    border: '#dcdcdc', paper: '#fdfdfd', accent: '#a8763a',
  },
  sepia: {
    name: '米黄', bg: '#faf5eb', fg: '#2b2520', dim: '#7a6e60',
    surface: '#f1e9d9', wash: 'rgba(43,37,32,.07)', track: 'rgba(43,37,32,.14)',
    border: '#ddd0b9', paper: '#fffaf1', accent: '#8a6a3b',
  },
  dark: {
    name: '深色', bg: '#1f1f1f', fg: '#cecece', dim: '#8a8a8a',
    surface: '#272727', wash: 'rgba(255,255,255,.08)', track: 'rgba(255,255,255,.16)',
    border: '#3a3a3a', paper: '#333333', accent: '#e7c27a',
  },
  sage: {
    name: '墨绿', bg: '#dff2df', fg: '#1e3520', dim: '#5c7160',
    surface: '#d0e7d1', wash: 'rgba(30,53,32,.07)', track: 'rgba(30,53,32,.15)',
    border: '#b9d6ba', paper: '#ecf9ec', accent: '#3e7b4a',
  },
};

const FONT_STACK = '-apple-system, "PingFang SC", "Helvetica Neue", "Noto Sans CJK SC", system-ui, sans-serif';
const MONO_STACK = 'ui-monospace, SFMono-Regular, Menlo, Consolas, monospace';
const BASE_PX = 17;

/* ------------------------------------------------------------------ *
 * 状态
 * ------------------------------------------------------------------ */

const state = {
  chapter: 0,
  scroll: 0,
  theme: 'paper',
  mode: 'A',
};

const size = { w: 0, h: 0 };
const dpr = Math.min(window.devicePixelRatio || 1, 3);

const canvas = document.getElementById('page');
const ctx = canvas.getContext('2d');
const viewport = document.getElementById('viewport');
const hintEl = document.getElementById('hint');
const deviceEl = document.getElementById('device');
const seekEl = document.getElementById('seek');

/* ------------------------------------------------------------------ *
 * 排版
 * ------------------------------------------------------------------ */

const layoutCtx = document.createElement('canvas').getContext('2d');
const layouts = new Map();

const TOKEN_RE = /[\u3000-\u303f\u4e00-\u9fff\uff00-\uffef]|[^\s\u3000-\u303f\u4e00-\u9fff\uff00-\uffef]+|\s+/g;

function wrapText(c, text, maxW) {
  const out = [];
  for (const para of String(text).split('\n')) {
    let line = '';
    const tokens = para.match(TOKEN_RE) || [];
    for (const tk of tokens) {
      if (/^\s+$/.test(tk)) {
        if (line && !line.endsWith(' ')) line += ' ';
        continue;
      }
      const test = line + tk;
      if (!line || c.measureText(test).width <= maxW) line = test;
      else { out.push(line.trimEnd()); line = tk; }
    }
    out.push(line.trimEnd());
  }
  return out.length ? out : [''];
}

function buildLayout(chapter, width) {
  const padX = 22;
  const maxW = Math.max(90, width - padX * 2);
  const lineH = Math.round(BASE_PX * 1.72);
  const blocks = [];
  let y = 16;

  for (const b of chapter.blocks) {
    if (b.type === 'h2') {
      y += 14;
      const px = Math.round(BASE_PX * 1.34);
      const lh = Math.round(BASE_PX * 1.95);
      layoutCtx.font = `600 ${px}px ${FONT_STACK}`;
      const lines = wrapText(layoutCtx, b.text, maxW);
      blocks.push({ type: 'h2', lines, y, lh, px, lead: (lh - px) / 2, padX, maxW });
      y += lines.length * lh + 12;
    } else if (b.type === 'quote') {
      const px = BASE_PX;
      layoutCtx.font = `${px}px ${FONT_STACK}`;
      const lines = wrapText(layoutCtx, b.text, maxW - 16);
      blocks.push({ type: 'quote', lines, y, lh: lineH, px, lead: (lineH - px) / 2, padX: padX + 16, maxW });
      y += lines.length * lineH + 18;
    } else if (b.type === 'code') {
      const px = Math.round(BASE_PX * 0.82);
      const lh = Math.round(px * 1.62);
      layoutCtx.font = `${px}px ${MONO_STACK}`;
      const lines = wrapText(layoutCtx, b.text, maxW - 26);
      const h = lines.length * lh + 22;
      blocks.push({ type: 'code', lines, y, lh, px, lead: 11, h, padX, maxW });
      y += h + 18;
    } else {
      const px = BASE_PX;
      layoutCtx.font = `${px}px ${FONT_STACK}`;
      const lines = wrapText(layoutCtx, b.text, maxW);
      blocks.push({ type: 'p', lines, y, lh: lineH, px, lead: (lineH - px) / 2, padX, maxW });
      y += lines.length * lineH + 15;
    }
  }
  return { blocks, height: y + 42, padX, maxW };
}

function layoutOf(i) {
  const key = i + '@' + Math.round(size.w);
  let L = layouts.get(key);
  if (!L) { L = buildLayout(CHAPTERS[i], size.w); layouts.set(key, L); }
  return L;
}

function contentHeight(i) { return layoutOf(i).height; }
function maxScrollOf(i) { return Math.max(0, contentHeight(i) - size.h); }

/* ------------------------------------------------------------------ *
 * 绘制
 * ------------------------------------------------------------------ */

function roundRect(c, x, y, w, h, r) {
  c.beginPath();
  if (c.roundRect) { c.roundRect(x, y, w, h, r); return; }
  c.moveTo(x + r, y);
  c.arcTo(x + w, y, x + w, y + h, r);
  c.arcTo(x + w, y + h, x, y + h, r);
  c.arcTo(x, y + h, x, y, r);
  c.arcTo(x, y, x + w, y, r);
  c.closePath();
}

/**
 * 把第 index 章按 scroll 画满整屏。卷曲时同一个函数被调两次：一次画
 * 露出来的新章，一次画正在翻走的旧章，所以两边一定是同一份排版。
 */
function drawChapter(c, index, scroll, w, h) {
  const th = THEMES[state.theme];
  const L = layoutOf(index);

  c.save();
  c.beginPath();
  c.rect(0, 0, w, h);
  c.clip();
  c.textBaseline = 'top';
  c.fillStyle = th.bg;
  c.fillRect(0, 0, w, h);
  c.translate(0, -scroll);

  for (const b of L.blocks) {
    const bottom = b.y + b.lines.length * b.lh;
    if (b.y > scroll + h + 260) break;
    if (bottom < scroll - 260) continue;

    if (b.type === 'code') {
      c.fillStyle = th.surface;
      roundRect(c, b.padX - 4, b.y, b.maxW + 8, b.h, 8);
      c.fill();
      c.fillStyle = th.fg;
      c.font = `${b.px}px ${MONO_STACK}`;
      b.lines.forEach((ln, k) => c.fillText(ln, b.padX + 9, b.y + b.lead + k * b.lh));
      continue;
    }

    if (b.type === 'quote') {
      c.fillStyle = th.border;
      c.fillRect(b.padX - 16, b.y + 3, 3, Math.max(6, b.lines.length * b.lh - 6));
      c.fillStyle = th.dim;
      c.font = `${b.px}px ${FONT_STACK}`;
      b.lines.forEach((ln, k) => c.fillText(ln, b.padX, b.y + b.lead + k * b.lh));
      continue;
    }

    c.fillStyle = th.fg;
    c.font = `${b.type === 'h2' ? 600 + ' ' : ''}${b.px}px ${FONT_STACK}`;
    b.lines.forEach((ln, k) => c.fillText(ln, b.padX, b.y + b.lead + k * b.lh));
  }

  c.restore();
}

/* ------------------------------------------------------------------ *
 * 卷曲
 *
 * travel 0..1：0 = 还没翻，1 = 整页已经过去。
 * 折线在 foldX，纸卷宽度 ROLL，折痕投影宽度 SHADOW。
 * ------------------------------------------------------------------ */

const ROLL = 34;
const SHADOW = 46;
const GRAB_TILT = 12;
const DRAG_TILT = 25;
const MAX_TILT = 28;

const curl = {
  active: false,
  animating: false,
  forward: true,
  travel: 0,
  tilt: 0,     // 弧度，折线的倾角
  grabY: 0,    // 折线穿过的高度
  from: null,  // { chapter, scroll }
  to: null,
};

/** 与 PageCurl.tilt 同一套数：抓住的位置给一个底角，拖动再加。 */
function tiltOf(grabY, dy, h) {
  if (h <= 0) return 0;
  const deg = (grabY / h - 0.5) * 2 * GRAB_TILT + (dy / h) * DRAG_TILT;
  return Math.max(-MAX_TILT, Math.min(MAX_TILT, deg)) * Math.PI / 180;
}

function beginCurl(forward, grabY) {
  const target = state.chapter + (forward ? 1 : -1);
  if (target < 0 || target >= CHAPTERS.length) { nudge(); return false; }

  curl.from = { chapter: state.chapter, scroll: state.scroll };
  curl.to = { chapter: target, scroll: forward ? 0 : maxScrollOf(target) };
  curl.forward = forward;
  curl.travel = 0;
  // 按钮触发的翻章没有手指位置，抓在偏上一点，折线才是一条斜的、像书的
  curl.grabY = grabY === undefined ? size.h * 0.24 : grabY;
  curl.tilt = tiltOf(curl.grabY, 0, size.h);
  curl.active = true;
  curl.animating = false;
  return true;
}

function commitCurl() {
  state.chapter = curl.to.chapter;
  state.scroll = curl.to.scroll;
  curl.active = false;
  curl.from = null;
  curl.to = null;
  syncChrome();
  syncHint();
  requestRender();
}

function cancelCurl() {
  curl.active = false;
  curl.animating = false;
  curl.from = null;
  curl.to = null;
  syncHint();
  requestRender();
}

function renderCurl(c, w, h) {
  const th = THEMES[state.theme];
  const t = Math.max(0, Math.min(1, curl.travel));
  const fwd = curl.forward;

  if (t < 0.004) { drawChapter(c, curl.from.chapter, curl.from.scroll, w, h); return; }
  if (t > 0.996) { drawChapter(c, curl.to.chapter, curl.to.scroll, w, h); return; }

  const foldX = fwd ? w * (1 - t) : w * t;
  const s = fwd ? 1 : -1;
  const rollX0 = fwd ? foldX - ROLL : foldX;
  // 倾角跟着手走到位才长满，和 PageCurl.tiltRamp 一样
  const a = curl.tilt * Math.min(1, t / 0.25);
  const TALL = h * 3;

  // 折线所在的坐标系：所有裁剪和投影都按它算，内容本身不旋转
  const frame = () => {
    c.translate(foldX, curl.grabY);
    c.rotate(a);
    c.translate(-foldX, -curl.grabY);
  };
  const unFrame = () => {
    c.translate(foldX, curl.grabY);
    c.rotate(-a);
    c.translate(-foldX, -curl.grabY);
  };
  const upright = () => c.setTransform(dpr, 0, 0, dpr, 0, 0);

  // 1. 底下已经是被翻开的新一页
  drawChapter(c, curl.to.chapter, curl.to.scroll, w, h);

  // 2. 折痕压在新页上的影
  c.save();
  frame();
  const gShadow = c.createLinearGradient(foldX, 0, foldX + s * SHADOW, 0);
  gShadow.addColorStop(0, 'rgba(0,0,0,0.42)');
  gShadow.addColorStop(0.3, 'rgba(0,0,0,0.2)');
  gShadow.addColorStop(0.7, 'rgba(0,0,0,0.05)');
  gShadow.addColorStop(1, 'rgba(0,0,0,0)');
  c.fillStyle = gShadow;
  c.fillRect(s > 0 ? foldX : foldX - SHADOW, -TALL, SHADOW, TALL * 2);
  c.restore();

  // 3. 还没翻走的那一块（平摊的旧页），被斜折线切掉
  c.save();
  frame();
  c.beginPath();
  const flatW = fwd ? foldX - ROLL + w : w * 2;
  c.rect(fwd ? -w : foldX + ROLL, -TALL, flatW, TALL * 2);
  c.clip();
  upright();
  drawChapter(c, curl.from.chapter, curl.from.scroll, w, h);
  c.restore();

  // 纸卷压在平页上的接触阴影
  c.save();
  frame();
  const s0 = fwd ? foldX - ROLL : foldX + ROLL;
  const gCast = c.createLinearGradient(s0, 0, s0 - s * SHADOW, 0);
  gCast.addColorStop(0, 'rgba(0,0,0,0.34)');
  gCast.addColorStop(0.55, 'rgba(0,0,0,0.1)');
  gCast.addColorStop(1, 'rgba(0,0,0,0)');
  c.fillStyle = gCast;
  c.fillRect(s > 0 ? s0 - SHADOW : s0, -TALL, SHADOW, TALL * 2);
  c.restore();

  // 4. 卷起来的那一段：镜像的旧页，盖一层纸背
  c.save();
  frame();
  c.beginPath();
  c.rect(rollX0, -TALL, ROLL, TALL * 2);
  c.clip();
  c.translate(2 * foldX, 0);
  c.scale(-1, 1);
  unFrame();
  drawChapter(c, curl.from.chapter, curl.from.scroll, w, h);
  c.restore();

  // 纸背，顺着折线铺开
  c.save();
  frame();
  const gPaper = c.createLinearGradient(rollX0, 0, rollX0 + ROLL, 0);
  const tints = fwd
    ? [[0, 0.955], [0.45, 0.99], [1, 0.93]]
    : [[0, 0.93], [0.55, 0.99], [1, 0.955]];
  for (const [p, alpha] of tints) gPaper.addColorStop(p, hexA(th.paper, alpha));
  c.fillStyle = gPaper;
  c.fillRect(rollX0, -TALL, ROLL, TALL * 2);

  // 纸卷的明暗：靠平页那端是接触阴影，中间正对读者最亮，折边略收
  const gRoll = c.createLinearGradient(rollX0, 0, rollX0 + ROLL, 0);
  const near = fwd ? 0.3 : 0.08;
  const far = fwd ? 0.08 : 0.3;
  gRoll.addColorStop(0, `rgba(0,0,0,${near})`);
  gRoll.addColorStop(0.46, 'rgba(0,0,0,0.02)');
  gRoll.addColorStop(0.9, 'rgba(0,0,0,0.02)');
  gRoll.addColorStop(1, `rgba(0,0,0,${far})`);
  c.fillStyle = gRoll;
  c.fillRect(rollX0, -TALL, ROLL, TALL * 2);

  // 折边：一条细高光加一层很薄的柔光，硬线会看起来像贴纸
  c.fillStyle = 'rgba(255,255,255,0.5)';
  c.fillRect(foldX - 1.2, -TALL, 1.6, TALL * 2);
  const gEdge = c.createLinearGradient(foldX - s * 9, 0, foldX, 0);
  gEdge.addColorStop(0, 'rgba(255,255,255,0)');
  gEdge.addColorStop(1, 'rgba(255,255,255,0.16)');
  c.fillStyle = gEdge;
  c.fillRect(s > 0 ? foldX - 9 : foldX, -TALL, 9, TALL * 2);
  c.restore();
}

function hexA(hex, alpha) {
  const n = parseInt(hex.slice(1), 16);
  return `rgba(${(n >> 16) & 255},${(n >> 8) & 255},${n & 255},${alpha})`;
}

/* ------------------------------------------------------------------ *
 * 渲染循环
 * ------------------------------------------------------------------ */

let pending = false;

function requestRender() {
  if (pending) return;
  pending = true;
  requestAnimationFrame(() => { pending = false; render(); });
}

function render() {
  ctx.setTransform(dpr, 0, 0, dpr, 0, 0);
  ctx.clearRect(0, 0, size.w, size.h);
  if (curl.active) renderCurl(ctx, size.w, size.h);
  else drawChapter(ctx, state.chapter, state.scroll, size.w, size.h);
}

function animateCurl(to, duration, done) {
  curl.animating = true;
  const from = curl.travel;
  const t0 = performance.now();
  const step = now => {
    const k = Math.min(1, (now - t0) / duration);
    const e = 1 - Math.pow(1 - k, 3);
    curl.travel = from + (to - from) * e;
    requestRender();
    if (k < 1) requestAnimationFrame(step);
    else { curl.animating = false; done(); }
  };
  requestAnimationFrame(step);
}

function autoTurn(forward) {
  if (curl.active) return;
  if (!beginCurl(forward)) return;
  animateCurl(1, 460, commitCurl);
}

/* ------------------------------------------------------------------ *
 * 滚动与界面同步
 * ------------------------------------------------------------------ */

function setScroll(v, recordOver) {
  const max = maxScrollOf(state.chapter);
  const clamped = Math.max(0, Math.min(max, v));
  state.scroll = clamped;
  if (recordOver && drag) drag.over = v - clamped;
  syncChrome();
  syncHint();
  requestRender();
}

function syncChrome() {
  const i = state.chapter;
  document.getElementById('ctitle').textContent = CHAPTERS[i].title;
  document.getElementById('cnum').textContent = `${i + 1} / ${CHAPTERS.length}`;

  const max = maxScrollOf(i);
  const p = max > 0 ? state.scroll / max : 0;
  document.getElementById('cpct').textContent = `本章 ${Math.round(p * 100)}%`;
  seekEl.value = String(Math.round(p * 1000));
  seekEl.style.setProperty('--fill', (p * 100).toFixed(1) + '%');
}

function syncHint() {
  const max = maxScrollOf(state.chapter);
  const nearEnd = max === 0 || max - state.scroll < 26;
  hintEl.classList.toggle('on', nearEnd && !curl.active && curl.to === null);
}

function nudge() {
  deviceEl.classList.remove('nudge');
  void deviceEl.offsetWidth;
  deviceEl.classList.add('nudge');
}

/* ------------------------------------------------------------------ *
 * 手势
 * ------------------------------------------------------------------ */

let drag = null;
const EDGE = 72;

canvas.addEventListener('pointerdown', e => {
  if (curl.animating) return;
  const rect = canvas.getBoundingClientRect();
  const lx = e.clientX - rect.left;

  drag = {
    x0: e.clientX, y0: e.clientY,
    lastX: e.clientX, lastT: performance.now(), vx: 0,
    scroll0: state.scroll,
    over: 0,
    top: rect.top,
    edge: state.mode === 'B' ? (lx > rect.width - EDGE ? 'right' : lx < EDGE ? 'left' : null) : null,
    axis: null,
    curlX0: 0,
  };
  canvas.setPointerCapture(e.pointerId);
  canvas.classList.add('grabbing');
});

canvas.addEventListener('pointermove', e => {
  if (!drag) return;

  const dx = e.clientX - drag.x0;
  const dy = e.clientY - drag.y0;
  const now = performance.now();
  drag.vx = (e.clientX - drag.lastX) / Math.max(1, now - drag.lastT);
  drag.lastX = e.clientX;
  drag.lastT = now;

  if (!drag.axis) {
    if (Math.abs(dy) > 9 && Math.abs(dy) > Math.abs(dx)) {
      drag.axis = 'scroll';
    } else if (drag.edge && Math.abs(dx) > 11) {
      if (beginCurl(drag.edge === 'right', e.clientY - drag.top)) {
        drag.axis = 'curl';
        drag.curlX0 = e.clientX;
      } else {
        drag.axis = 'scroll';
        drag.scroll0 = state.scroll;
        drag.y0 = e.clientY;
        drag.x0 = e.clientX;
      }
    }
    if (!drag.axis) return;
  }

  if (drag.axis === 'scroll') {
    setScroll(drag.scroll0 - dy, true);
  } else if (curl.active && !curl.animating) {
    const span = Math.max(140, size.w * 0.92);
    const raw = curl.forward ? (drag.curlX0 - e.clientX) : (e.clientX - drag.curlX0);
    curl.travel = Math.max(0, Math.min(1, raw / span));
    curl.tilt = tiltOf(curl.grabY, e.clientY - drag.y0, size.h);
    requestRender();
  }
});

function endDrag(e) {
  if (!drag) return;
  const d = drag;
  drag = null;
  canvas.classList.remove('grabbing');

  if (d.axis === 'curl' && curl.active && !curl.animating) {
    const fling = Math.abs(d.vx) > 0.55;
    const past = curl.travel > 0.42;
    if (past || fling) {
      animateCurl(1, Math.round(120 + 320 * (1 - curl.travel)), commitCurl);
    } else {
      animateCurl(0, 300, cancelCurl);
    }
    return;
  }

  // 章末继续上滑 = 翻下一章；章首继续下滑 = 翻上一章
  // over 是手指把滚动拉过边界的那一截：在底部继续上滑是正的
  if (d.axis === 'scroll') {
    if (d.over > 54) autoTurn(true);
    else if (d.over < -54) autoTurn(false);
  }
  if (e && e.pointerId !== undefined && canvas.hasPointerCapture(e.pointerId)) {
    canvas.releasePointerCapture(e.pointerId);
  }
}

canvas.addEventListener('pointerup', endDrag);
canvas.addEventListener('pointercancel', endDrag);

let wheelOver = 0;

canvas.addEventListener('wheel', e => {
  e.preventDefault();
  if (curl.active) return;

  const max = maxScrollOf(state.chapter);
  const atBottom = e.deltaY > 0 && state.scroll >= max - 0.5;
  const atTop = e.deltaY < 0 && state.scroll <= 0.5;

  if (atBottom || atTop) {
    wheelOver += e.deltaY;
    if (Math.abs(wheelOver) > 220) {
      wheelOver = 0;
      autoTurn(atBottom);
    }
  } else {
    wheelOver = 0;
  }
  setScroll(state.scroll + e.deltaY * 1.1, false);
}, { passive: false });

window.addEventListener('keydown', e => {
  if (e.key === 'ArrowRight') { e.preventDefault(); autoTurn(true); }
  else if (e.key === 'ArrowLeft') { e.preventDefault(); autoTurn(false); }
  else if (e.key === 'ArrowDown') { e.preventDefault(); setScroll(state.scroll + 220, false); }
  else if (e.key === 'ArrowUp') { e.preventDefault(); setScroll(state.scroll - 220, false); }
});

/* ------------------------------------------------------------------ *
 * 侧栏
 * ------------------------------------------------------------------ */

document.getElementById('prev').addEventListener('click', () => autoTurn(false));
document.getElementById('next').addEventListener('click', () => autoTurn(true));

seekEl.addEventListener('input', () => {
  if (curl.active) return;
  const max = maxScrollOf(state.chapter);
  state.scroll = (Number(seekEl.value) / 1000) * max;
  const p = Number(seekEl.value) / 10;
  seekEl.style.setProperty('--fill', p.toFixed(1) + '%');
  document.getElementById('cpct').textContent = `本章 ${Math.round(p)}%`;
  syncHint();
  requestRender();
});

const modeNote = document.getElementById('modeNote');
const MODE_NOTE = {
  A: '<b>A</b> 只做过渡：翻章时把旧章整屏卷走，手指不参与。改动最小，没有手势冲突，但读者不能中途反悔。',
  B: '<b>B</b> 跟手：在页面左右边缘 72px 内往里拖，页跟着手指卷；拖不到一半松手会躺回去。代价是要和代码块的横向滚动抢手势。',
};

document.getElementById('modeSeg').addEventListener('click', e => {
  const btn = e.target.closest('button[data-mode]');
  if (!btn) return;
  state.mode = btn.dataset.mode;
  for (const b of document.querySelectorAll('#modeSeg button')) b.classList.toggle('on', b === btn);
  modeNote.innerHTML = MODE_NOTE[state.mode];
});

const themeRow = document.getElementById('themeRow');
for (const [key, th] of Object.entries(THEMES)) {
  const b = document.createElement('button');
  b.className = 'sw' + (key === state.theme ? ' on' : '');
  b.dataset.theme = key;
  b.style.background = th.bg;
  b.title = th.name;
  b.innerHTML = `<span style="color:${th.fg}">Aa</span>`;
  themeRow.appendChild(b);
}

themeRow.addEventListener('click', e => {
  const btn = e.target.closest('button[data-theme]');
  if (!btn) return;
  state.theme = btn.dataset.theme;
  applyTheme();
  for (const b of themeRow.children) b.classList.toggle('on', b === btn);
});

function applyTheme() {
  const th = THEMES[state.theme];
  const s = deviceEl.style;
  s.setProperty('--bg', th.bg);
  s.setProperty('--fg', th.fg);
  s.setProperty('--dim', th.dim);
  s.setProperty('--surface', th.surface);
  s.setProperty('--wash', th.wash);
  s.setProperty('--track', th.track);
  s.setProperty('--accent', th.accent);
  requestRender();
}

/* ------------------------------------------------------------------ *
 * 尺寸
 * ------------------------------------------------------------------ */

function resize() {
  const r = canvas.getBoundingClientRect();
  if (r.width < 1 || r.height < 1) return;
  size.w = r.width;
  size.h = r.height;
  canvas.width = Math.round(size.w * dpr);
  canvas.height = Math.round(size.h * dpr);
  layouts.clear();
  state.scroll = Math.min(state.scroll, maxScrollOf(state.chapter));
  syncChrome();
  syncHint();
  requestRender();
}

new ResizeObserver(resize).observe(viewport);
window.addEventListener('resize', resize);

/* ------------------------------------------------------------------ *
 * 起步
 * ------------------------------------------------------------------ */

applyTheme();
modeNote.innerHTML = MODE_NOTE[state.mode];
resize();

// 调试用：index.html#curl=0.45 停在翻页中途，方便看一帧的几何。
// 也可以带 theme=dark、mode=B、chapter=2。
const hash = new URLSearchParams(location.hash.slice(1));
if (hash.has('theme') && THEMES[hash.get('theme')]) {
  state.theme = hash.get('theme');
  applyTheme();
  for (const b of themeRow.children) b.classList.toggle('on', b.dataset.theme === state.theme);
}
if (hash.has('mode') && (hash.get('mode') === 'A' || hash.get('mode') === 'B')) {
  state.mode = hash.get('mode');
  for (const b of document.querySelectorAll('#modeSeg button')) {
    b.classList.toggle('on', b.dataset.mode === state.mode);
  }
  modeNote.innerHTML = MODE_NOTE[state.mode];
}
if (hash.has('chapter')) {
  const i = Math.max(0, Math.min(CHAPTERS.length - 1, Number(hash.get('chapter')) || 0));
  state.chapter = i;
  state.scroll = 0;
  syncChrome();
  syncHint();
}
if (hash.has('curl')) {
  if (beginCurl(hash.get('curlBack') !== '1')) {
    curl.travel = Math.max(0, Math.min(1, Number(hash.get('curl')) || 0));
    syncChrome();
    syncHint();
    requestRender();
  }
}
// #turn=1 自动播一次翻章，用来确认动画到落地这条链路是通的
if (hash.has('turn')) {
  setTimeout(() => autoTurn(hash.get('turn') !== 'back'), 120);
}
