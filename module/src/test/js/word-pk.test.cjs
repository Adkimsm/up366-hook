const { test } = require('node:test');
const assert = require('node:assert/strict');
const fs = require('node:fs');
const path = require('node:path');
const { JSDOM } = require('jsdom');

const scriptDir = path.resolve(__dirname, '../../../build/generated-test-scripts');
const probeScript = fs.readFileSync(path.join(scriptDir, 'word-pk-probe.js'), 'utf8');
const start100Script = fs.readFileSync(path.join(scriptDir, 'word-pk-start-100.js'), 'utf8');
const start0Script = fs.readFileSync(path.join(scriptDir, 'word-pk-start-0.js'), 'utf8');
const statusScript = fs.readFileSync(path.join(scriptDir, 'word-pk-status.js'), 'utf8');
const stopScript = fs.readFileSync(path.join(scriptDir, 'word-pk-stop.js'), 'utf8');

function makeDom(html) {
  const dom = new JSDOM(html, {
    url: 'file:///data/user/0/com.up366.mobile/files/flipbook/0156577C1FC3EBED47B6F91F8CB978DD/study.html#/pking',
    runScripts: 'outside-only'
  });
  const proto = dom.window.Element.prototype;
  proto.getBoundingClientRect = function () {
    const s = dom.window.getComputedStyle(this);
    if (s.display === 'none' || s.visibility === 'hidden') {
      return { x: 0, y: 0, width: 0, height: 0, top: 0, left: 0, right: 0, bottom: 0 };
    }
    return { x: 0, y: 0, width: 120, height: 40, top: 0, left: 0, right: 120, bottom: 40 };
  };
  return dom;
}

function sleep(ms) {
  return new Promise(resolve => setTimeout(resolve, ms));
}

test('probe detects lobby shell before start as well as active choice and spell views', () => {
  const lobby = makeDom('<div id="app" class="word mobile"><div class="u3-page-index"><div class="word-pk"></div></div></div>');
  const p1 = JSON.parse(lobby.window.eval(probeScript));
  assert.equal(p1.pkShell, true);
  assert.equal(p1.choice, false);
  assert.equal(p1.spell, false);
  lobby.window.close();

  const choice = makeDom('<div id="app" class="word"><div class="u3-pk-core"></div></div>');
  const p2 = JSON.parse(choice.window.eval(probeScript));
  assert.equal(p2.choice, true);
  choice.window.close();

  const spell = makeDom('<div id="app" class="word"><div class="u3-spell"></div></div>');
  const p3 = JSON.parse(spell.window.eval(probeScript));
  assert.equal(p3.spell, true);
  spell.window.close();
});

test('choice PK reads chineseAnswer / word.en, clicks exact option, speeds up isPlus, and cleans up on stop', async () => {
  const dom = makeDom(`
    <div id="app" class="word mobile">
      <div class="u3-pk-core">
        <div class="u3-pk-core__cn">apple</div>
        <div class="u3-pk-core__word"><span class="u3-pk-core__text">香蕉</span></div>
        <div class="u3-pk-core__word"><span class="u3-pk-core__text">苹果</span></div>
        <div class="u3-pk-core__word"><span class="u3-pk-core__text">橙子</span></div>
      </div>
    </div>
  `);
  const root = dom.window.document.querySelector('.u3-pk-core');
  const clicked = [];
  let timerCleared = false;
  const pageVm = {
    isPlus: false,
    timer: null,
    next() {
      pageVm.nextCalls = (pageVm.nextCalls || 0) + 1;
    }
  };
  const pkVm = {
    $parent: pageVm,
    en2cn: true,
    disabled: false,
    clickFlag: false,
    curIndex: -1,
    isWrong: false,
    isAnimationScale: false,
    isAnimationPop: false,
    showToastWrong: false,
    updateLocation: 1,
    word: { en: 'apple', cn: '(水果) 苹果；大苹果' },
    chineseAnswer: { text: '苹果' }
  };
  root.__vue__ = pkVm;

  const opts = dom.window.document.querySelectorAll('.u3-pk-core__word');
  opts.forEach(opt => {
    opt.addEventListener('click', () => {
      clicked.push(opt.textContent.trim());
      // Simulate PKCore animation completing and parent setting isPlus + 400ms timer.
      pageVm.isPlus = true;
      pageVm.timer = dom.window.setTimeout(() => { timerCleared = false; }, 400);
    });
  });

  const started = JSON.parse(dom.window.eval(start100Script));
  assert.equal(started.running, true);
  assert.equal(started.mode, 'choice');
  assert.equal(started.correct, 1);
  assert.deepEqual(clicked, ['苹果']);
  assert.ok(dom.window.document.getElementById('up366-pk-skip-style'), 'skip CSS should be injected');

  // Wait > SPEEDUP_SETTLE_MS (100ms) + a couple fast ticks (40ms) for early isPlus dismissal.
  await sleep(220);
  assert.equal(pageVm.isPlus, false, 'page.isPlus should be dismissed early');
  assert.equal(pageVm.timer, null, 'page.timer should be cleared');
  assert.equal(timerCleared, false);

  // Switch to cn2en question and verify word.en matching.
  pkVm.en2cn = false;
  pkVm.updateLocation = 2;
  pkVm.word = { en: 'senior', cn: '高级的' };
  pkVm.chineseAnswer = { text: '高级的' };
  root.querySelector('.u3-pk-core__cn').textContent = '高级的';
  opts[0].querySelector('.u3-pk-core__text').textContent = 'junior';
  opts[1].querySelector('.u3-pk-core__text').textContent = 'senior';
  opts[2].querySelector('.u3-pk-core__text').textContent = 'minor';

  await sleep(120);
  assert.deepEqual(clicked, ['苹果', 'senior']);

  const stopped = JSON.parse(dom.window.eval(stopScript));
  assert.equal(stopped.running, false);
  assert.equal(stopped.answered, 2);
  assert.equal(stopped.correct, 2);
  assert.equal(dom.window.document.getElementById('up366-pk-skip-style'), null, 'skip CSS must be removed on stop');
  dom.window.close();
});

test('choice PK with 0% accuracy intentionally clicks a wrong option and dismisses showToastWrong', async () => {
  const dom = makeDom(`
    <div class="u3-pk-core">
      <div class="u3-pk-core__cn">苹果</div>
      <div class="u3-pk-core__word">apple</div>
      <div class="u3-pk-core__word">banana</div>
    </div>
  `);
  const root = dom.window.document.querySelector('.u3-pk-core');
  const clicked = [];
  const pkVm = {
    en2cn: false,
    disabled: false,
    clickFlag: false,
    curIndex: -1,
    isWrong: false,
    showToastWrong: false,
    updateLocation: 1,
    word: { en: 'apple', cn: '苹果' }
  };
  root.__vue__ = pkVm;
  root.querySelectorAll('.u3-pk-core__word').forEach(opt => {
    opt.addEventListener('click', () => {
      clicked.push(opt.textContent.trim());
      pkVm.isWrong = true;
      pkVm.showToastWrong = true;
    });
  });

  const started = JSON.parse(dom.window.eval(start0Script));
  assert.deepEqual(clicked, ['banana']);
  assert.equal(started.wrong, 1);

  await sleep(220);
  assert.equal(pkVm.showToastWrong, false, 'wrong toast should be dismissed early');

  dom.window.eval(stopScript);
  dom.window.close();
});

test('spell PK reads SpellpkCore charList directly and clicks fragments in order', async () => {
  const dom = makeDom(`
    <div class="u3-spell u3-page-pking__pk-core">
      <div class="u3-spell__answer-list">
        <div class="u3-spell__answer-col"><div class="u3-spell__answer-right" id="f2">ple</div></div>
        <div class="u3-spell__answer-col"><div class="u3-spell__answer-right" id="f1">ap</div></div>
      </div>
    </div>
  `);
  const root = dom.window.document.querySelector('.u3-spell');
  const f1 = dom.window.document.getElementById('f1');
  const f2 = dom.window.document.getElementById('f2');
  const clicks = [];
  const pageVm = { isPlus: false, timer: null, next() {} };
  const wordObj = { index: 0, en: 'apple', cn: '苹果' };
  const spellVm = {
    $parent: pageVm,
    $refs: { char1: [f1], char2: [f2] },
    isHanding: false,
    curIndex: 0,
    wordIndex: 0,
    lastCharIndexList: [1],
    charList: [
      { value: 'ap', indexOfWord: 0, indexOfChar: 0, ref: 'char1', word: wordObj },
      { value: 'ple', indexOfWord: 1, indexOfChar: 1, ref: 'char2', word: wordObj }
    ]
  };
  root.__vue__ = spellVm;

  [f1, f2].forEach(el => {
    el.addEventListener('click', () => {
      clicks.push(el.textContent.trim());
      spellVm.curIndex++;
      if (spellVm.curIndex === 2) {
        pageVm.isPlus = true;
      }
    });
  });

  dom.window.eval(start100Script);
  await sleep(260);

  const st = JSON.parse(dom.window.eval(statusScript));
  assert.equal(st.mode, 'spell');
  assert.deepEqual(clicks, ['ap', 'ple']);
  assert.equal(st.answered, 1);
  assert.equal(st.correct, 1);
  assert.equal(pageVm.isPlus, false, 'spell page.isPlus should also be dismissed early');

  dom.window.eval(stopScript);
  dom.window.close();
});

test('spell PK falls back to DOM complex-content + DFS when Vue charList is absent', async () => {
  const dom = makeDom(`
    <div class="u3-spell u3-page-pking__pk-core">
      <div class="u3-spell__word-cn is-active">苹果</div>
      <div class="u3-spell__fill-list">
        <div class="u3-spell__complex-content">apple</div>
        <div class="u3-spell__fill-blank is-active"></div>
        <div class="u3-spell__fill-blank"></div>
      </div>
      <div class="u3-spell__answer-col"><div class="u3-spell__answer-right">ple</div></div>
      <div class="u3-spell__answer-col"><div class="u3-spell__answer-right">ap</div></div>
    </div>
  `);
  const blanks = dom.window.document.querySelectorAll('.u3-spell__fill-blank');
  const clicks = [];
  dom.window.document.querySelectorAll('.u3-spell__answer-right').forEach(el => {
    el.addEventListener('click', () => {
      clicks.push(el.textContent.trim());
      if (clicks.length === 1) {
        blanks[0].classList.remove('is-active');
        blanks[1].classList.add('is-active');
      }
    });
  });

  dom.window.eval(start100Script);
  await sleep(160);

  const st = JSON.parse(dom.window.eval(statusScript));
  assert.deepEqual(clicks, ['ap', 'ple']);
  assert.equal(st.answered, 1);
  assert.equal(st.correct, 1);

  dom.window.eval(stopScript);
  dom.window.close();
});

test('page-level fetch hook rewrites submitJson duration and wordInfos answerTime', () => {
  const dom = makeDom('<div id="app" class="word"></div>');
  let capturedBody = null;
  dom.window.fetch = function (url, init) {
    capturedBody = init.body;
    return Promise.resolve({ ok: true });
  };

  dom.window.eval(start100Script);

  const payload = {
    duration: 1500,
    wordInfos: [
      { en: 'a', answerTime: 10 },
      { en: 'b', answerTime: 20 }
    ]
  };
  const body = 'courseId=1&submitJson=' + encodeURIComponent(JSON.stringify(payload));
  dom.window.fetch('https://wordsbtl-api.up366.cn/client/wordsbtl/student/submit', {
    method: 'POST',
    body
  });

  assert.ok(capturedBody);
  const params = new URLSearchParams(capturedBody);
  const rewritten = JSON.parse(params.get('submitJson'));
  assert.equal(rewritten.duration, 60000);
  assert.ok(rewritten.wordInfos[0].answerTime < rewritten.wordInfos[1].answerTime);
  assert.ok(rewritten.wordInfos[0].answerTime > 1700000000000);

  // Also covers 错题本单词 PK (/submit/practice).
  capturedBody = null;
  const practiceBody = 'practiceId=P1&submitJson=' + encodeURIComponent(JSON.stringify(payload));
  dom.window.fetch('https://wordsbtl-api.up366.cn/client/wordsbtl/student/submit/practice', {
    method: 'POST',
    body: practiceBody
  });
  assert.ok(capturedBody);
  const practiceParams = new URLSearchParams(capturedBody);
  const practiceRewritten = JSON.parse(practiceParams.get('submitJson'));
  assert.equal(practiceRewritten.duration, 60000);
  assert.ok(practiceRewritten.wordInfos[0].answerTime < practiceRewritten.wordInfos[1].answerTime);

  dom.window.eval(stopScript);
  dom.window.close();
});

test('dormant pageHooks stays pass-through until activated, accelerates captured refs, and restores cleanly', async () => {
  const dormantScript = fs.readFileSync(path.join(scriptDir, 'automation-hooks-dormant.js'), 'utf8');
  const activateScript = fs.readFileSync(path.join(scriptDir, 'automation-hooks-activate.js'), 'utf8');
  const restoreScript = fs.readFileSync(path.join(scriptDir, 'automation-hooks-restore.js'), 'utf8');

  const dom = makeDom('<div id="app"></div>');
  assert.equal(dom.window.eval(dormantScript), 'dormant');

  // Simulate page script capturing Date.now and setTimeout during init.
  const capturedDateNow = dom.window.Date.now;
  const capturedSetTimeout = dom.window.setTimeout;

  // While dormant, Date.now stays 1x real time and long timers are NOT compressed.
  const realStart = Date.now();
  const d0 = capturedDateNow();
  await sleep(60);
  const d1 = capturedDateNow();
  const realElapsed = Date.now() - realStart;
  assert.ok((d1 - d0) < realElapsed * 3, `dormant Date.now drifted: ${d1 - d0}ms vs ${realElapsed}ms`);
  assert.equal(dom.window.__up366_hooks.clockCalls, 0);

  let longTimerFiredEarly = false;
  const longId = capturedSetTimeout(() => { longTimerFiredEarly = true; }, 500);
  await sleep(120);
  assert.equal(longTimerFiredEarly, false, 'dormant setTimeout must not compress timers');
  dom.window.clearTimeout(longId);
  assert.equal(dom.window.__up366_hooks.timerCalls, 0);

  // Activating accelerates the ALREADY CAPTURED references.
  assert.equal(dom.window.eval(activateScript), 'activated');
  const a0 = capturedDateNow();
  await sleep(50);
  const a1 = capturedDateNow();
  assert.ok((a1 - a0) >= 800, `activated Date.now should run ~40x, got ${a1 - a0}ms`);

  let compressedFired = false;
  const tStart = Date.now();
  await new Promise(resolve => {
    capturedSetTimeout(() => { compressedFired = true; resolve(); }, 5000);
  });
  assert.equal(compressedFired, true);
  assert.ok(Date.now() - tStart < 500, 'activated setTimeout must compress 5000ms timer');

  // Restoring deactivates captured references immediately.
  const stats = JSON.parse(dom.window.eval(restoreScript));
  assert.ok(stats.timerCalls >= 1);
  assert.ok(stats.clockCalls >= 2);
  assert.equal(dom.window.__up366_hooks, undefined);

  const r0 = capturedDateNow();
  await sleep(60);
  const r1 = capturedDateNow();
  assert.ok((r1 - r0) < 300, `restored captured Date.now must return to 1x, got ${r1 - r0}ms`);

  dom.window.close();
});

test('WordPk startScript defensively clears active automation pageHooks', async () => {
  const activateScript = fs.readFileSync(path.join(scriptDir, 'automation-hooks-activate.js'), 'utf8');
  const dom = makeDom('<div id="app" class="word"></div>');

  assert.equal(dom.window.eval(activateScript), 'ok');
  assert.ok(dom.window.__up366_hooks && dom.window.__up366_hooks.active === true);

  dom.window.eval(start100Script);
  assert.equal(dom.window.__up366_hooks, undefined, 'WordPk must clear lingering automation hooks');

  const t0 = dom.window.Date.now();
  await sleep(60);
  const t1 = dom.window.Date.now();
  assert.ok((t1 - t0) < 300, `Date.now must be real time after WordPk start, got ${t1 - t0}ms`);

  dom.window.eval(stopScript);
  dom.window.close();
});
