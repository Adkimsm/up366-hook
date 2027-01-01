const { test } = require('node:test');
const assert = require('node:assert/strict');
const fs = require('node:fs');
const path = require('node:path');
const { JSDOM } = require('jsdom');

const scriptDir = path.resolve(__dirname, '../../../build/generated-test-scripts');
const probeScript = fs.readFileSync(path.join(scriptDir, 'auto-boat-probe.js'), 'utf8');
const start100Script = fs.readFileSync(path.join(scriptDir, 'auto-boat-start-100.js'), 'utf8');
const start0Script = fs.readFileSync(path.join(scriptDir, 'auto-boat-start-0.js'), 'utf8');
const statusScript = fs.readFileSync(path.join(scriptDir, 'auto-boat-status.js'), 'utf8');
const stopScript = fs.readFileSync(path.join(scriptDir, 'auto-boat-stop.js'), 'utf8');

function makeDom(html = '<canvas id="GameCanvas"></canvas>') {
  return new JSDOM(html, {
    url: 'https://regatta.up366.cn/index.html',
    runScripts: 'outside-only'
  });
}

function sleep(ms) {
  return new Promise(resolve => setTimeout(resolve, ms));
}

function installCocosMock(win, components) {
  function Component() {}
  const scene = {
    getComponentsInChildren(type) {
      return type === Component ? components : [];
    }
  };
  win.cc = {
    Component,
    Button: { EventType: { CLICK: 'click' } },
    EventType: { CLICK: 'click' },
    director: {
      getScene() {
        return scene;
      }
    }
  };
  return { scene, Component };
}

function makeAnswerArea({
  wordId = 101,
  answerIndex = 1,
  questionStartMs = 1000,
  canAnswer = () => true,
  emitHandlesSelect = true,
  onNextQuestion = null
} = {}) {
  const emitted = [];
  const selected = [];
  let nextCalls = 0;

  const aa = {
    isValid: true,
    node: { isValid: true },
    _wordId: wordId,
    _answerIndex: answerIndex,
    _questionStartMs: questionStartMs,
    _answered: false,
    bgTweenDuration: 0.35,
    nextClickAnimDuration: 0.5,
    options: [],
    canAnswer,
    onSelect(idx) {
      selected.push(idx);
      aa._answered = true;
    },
    onNext() {
      nextCalls++;
      if (onNextQuestion) onNextQuestion(aa, nextCalls);
    }
  };

  for (let i = 0; i < 4; i++) {
    const idx = i;
    aa.options.push({
      isValid: true,
      clickAnimDuration: 0.25,
      node: {
        isValid: true,
        active: true,
        emit(evType) {
          emitted.push({ idx, evType });
          if (emitHandlesSelect) {
            aa.onSelect(idx);
          }
        }
      }
    });
  }

  return {
    aa,
    emitted,
    selected,
    getNextCalls: () => nextCalls
  };
}

test('probe detects GameCanvas, window.cc, and Cocos AnswerArea', () => {
  const dom = makeDom();
  const p0 = JSON.parse(dom.window.eval(probeScript));
  assert.equal(p0.hasCanvas, true);
  assert.equal(p0.hasCc, false);
  assert.equal(p0.hasArea, false);
  assert.ok(p0.href.includes('regatta.up366.cn'));

  const components = [];
  installCocosMock(dom.window, components);
  const p1 = JSON.parse(dom.window.eval(probeScript));
  assert.equal(p1.hasCc, true);
  assert.equal(p1.hasArea, false);

  const { aa } = makeAnswerArea();
  components.push(aa);
  const p2 = JSON.parse(dom.window.eval(probeScript));
  assert.equal(p2.hasCc, true);
  assert.equal(p2.hasArea, true);
  dom.window.close();
});

test('100% accuracy clicks correct option, compresses and restores skipAnim durations, and advances via onNext', async () => {
  const dom = makeDom();
  const { aa, emitted, selected, getNextCalls } = makeAnswerArea({
    wordId: 1,
    answerIndex: 2,
    questionStartMs: 1000,
    emitHandlesSelect: false,
    onNextQuestion(area, count) {
      if (count === 1) {
        area._wordId = 2;
        area._answerIndex = 0;
        area._questionStartMs = 2000;
        area._answered = false;
      }
    }
  });
  installCocosMock(dom.window, [aa]);

  const started = JSON.parse(dom.window.eval(start100Script));
  assert.equal(started.running, true);
  assert.equal(started.inArea, true);
  assert.equal(started.answered, 1);
  assert.equal(started.correct, 1);
  assert.equal(started.wrong, 0);

  // Confirm emit fired and onSelect fallback executed when emit did not set _answered.
  assert.deepEqual(emitted, [{ idx: 2, evType: 'click' }]);
  assert.deepEqual(selected, [2]);

  // Confirm skipAnim compressed durations and saved backups.
  assert.equal(aa.bgTweenDuration, 0);
  assert.equal(aa.nextClickAnimDuration, 0.01);
  assert.equal(aa.__u366_bg, 0.35);
  assert.equal(aa.__u366_next, 0.5);
  for (const opt of aa.options) {
    assert.equal(opt.clickAnimDuration, 0.01);
    assert.equal(opt.__u366_click, 0.25);
  }

  // Wait for fast ticks to call onNext() and answer the second question.
  await sleep(160);
  assert.ok(getNextCalls() >= 1, 'onNext() should advance after answering');
  assert.deepEqual(selected, [2, 0]);

  const stopped = JSON.parse(dom.window.eval(stopScript));
  assert.equal(stopped.running, false);
  assert.equal(stopped.answered, 2);
  assert.equal(stopped.correct, 2);

  // Confirm exact duration restoration and backup deletion on stop.
  assert.equal(aa.bgTweenDuration, 0.35);
  assert.equal(aa.nextClickAnimDuration, 0.5);
  assert.equal('__u366_bg' in aa, false);
  assert.equal('__u366_next' in aa, false);
  for (const opt of aa.options) {
    assert.equal(opt.clickAnimDuration, 0.25);
    assert.equal('__u366_click' in opt, false);
  }

  dom.window.close();
});

test('0% accuracy intentionally clicks a wrong option', () => {
  const dom = makeDom();
  const { aa, emitted, selected } = makeAnswerArea({
    wordId: 10,
    answerIndex: 1,
    questionStartMs: 5000,
    emitHandlesSelect: true
  });
  installCocosMock(dom.window, [aa]);

  const started = JSON.parse(dom.window.eval(start0Script));
  assert.equal(started.answered, 1);
  assert.equal(started.correct, 0);
  assert.equal(started.wrong, 1);
  assert.equal(emitted.length, 1);
  assert.notEqual(emitted[0].idx, 1);
  assert.deepEqual(selected, [emitted[0].idx]);

  dom.window.eval(stopScript);
  assert.equal(aa.bgTweenDuration, 0.35);
  assert.equal(aa.nextClickAnimDuration, 0.5);
  dom.window.close();
});

test('pauses without clicking when canAnswer() returns false, then resumes when true', async () => {
  const dom = makeDom();
  let allowAnswer = false;
  const { aa, emitted, selected } = makeAnswerArea({
    wordId: 20,
    answerIndex: 3,
    questionStartMs: 9000,
    canAnswer: () => allowAnswer
  });
  installCocosMock(dom.window, [aa]);

  const started = JSON.parse(dom.window.eval(start100Script));
  assert.equal(started.answered, 0);
  assert.equal(started.lastError, 'cannot_answer');
  assert.equal(emitted.length, 0);
  assert.equal(selected.length, 0);

  allowAnswer = true;
  await sleep(100);

  const st = JSON.parse(dom.window.eval(statusScript));
  assert.equal(st.answered, 1);
  assert.equal(st.correct, 1);
  assert.equal(st.lastError, '');
  assert.deepEqual(selected, [3]);

  dom.window.eval(stopScript);
  dom.window.close();
});
