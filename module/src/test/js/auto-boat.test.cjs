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

function installCocosMock(win, components, { useSceneWalkFallback = false } = {}) {
  function Component() {}
  const scene = useSceneWalkFallback
    ? {
        _components: [],
        _children: [{ _components: components, _children: [] }]
      }
    : {
        getComponentsInChildren(type) {
          return type === Component ? components : [];
        }
      };
  win.cc = {
    Component: useSceneWalkFallback ? null : Component,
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

function makeAnswerAreaV1({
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

  return { aa, emitted, selected, getNextCalls: () => nextCalls };
}

function makeV2Game(questions) {
  let qIdx = 0;
  const selected = [];
  let nextCalls = 0;
  let wrongDismissed = 0;

  const wrongCard = {
    isValid: true,
    node: { isValid: true, active: false },
    _wordText: '',
    _wordMeaning: '',
    _remain: 3,
    nextBtn: { interactable: false },
    _stopCountdown() {
      wrongCard._remain = 0;
    },
    _setNextEnabled(on) {
      wrongCard.nextBtn.interactable = !!on;
    },
    _onNextClick() {
      if (!wrongCard.nextBtn.interactable) return;
      wrongDismissed++;
      wrongCard.node.active = false;
      aa.onNext();
    }
  };

  const aa = {
    isValid: true,
    node: { isValid: true },
    _question: questions[0],
    _selectedIndex: null,
    _questionStartMs: 1000,
    bgTweenDuration: 0.35,
    nextClickAnimDuration: 0.5,
    nextBtn: { interactable: false },
    options: [],
    canAnswer: () => true,
    onSelect(idx) {
      if (aa._selectedIndex !== null) return;
      aa._selectedIndex = idx;
      const q = aa._question;
      selected.push({ qid: q.questionId, idx, text: q.optionList[idx].text });
      // Simulate server grading
      if (idx === q.correctIdx) {
        aa.nextBtn.interactable = true;
      } else {
        wrongCard._wordText = q.questionText;
        wrongCard._wordMeaning = q.optionList[q.correctIdx].text;
        wrongCard._remain = 3;
        wrongCard.nextBtn.interactable = false;
        wrongCard.node.active = true;
      }
    },
    onNext() {
      nextCalls++;
      aa.nextBtn.interactable = false;
      qIdx++;
      if (qIdx < questions.length) {
        aa._question = questions[qIdx];
        aa._selectedIndex = null;
        aa._questionStartMs += 1000;
      }
    }
  };

  for (let i = 0; i < 2; i++) {
    const idx = i;
    aa.options.push({
      isValid: true,
      clickAnimDuration: 0.25,
      node: {
        isValid: true,
        active: true,
        emit() {
          aa.onSelect(idx);
        }
      }
    });
  }

  return {
    aa,
    wrongCard,
    selected,
    getNextCalls: () => nextCalls,
    getWrongDismissed: () => wrongDismissed
  };
}

test('probe detects GameCanvas, window.cc, and both v1 and v2 Cocos AnswerArea', () => {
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

  const { aa } = makeAnswerAreaV1();
  components.push(aa);
  const p2 = JSON.parse(dom.window.eval(probeScript));
  assert.equal(p2.hasArea, true);
  assert.equal(p2.protocol, 'v1');
  dom.window.close();

  const dom2 = makeDom();
  const game = makeV2Game([
    {
      questionId: 'Q1',
      questionText: 'ruin',
      optionList: [{ optionId: 1, text: '废墟' }, { optionId: 2, text: '药' }],
      correctIdx: 0
    }
  ]);
  installCocosMock(dom2.window, [game.aa, game.wrongCard], { useSceneWalkFallback: true });
  const p3 = JSON.parse(dom2.window.eval(probeScript));
  assert.equal(p3.hasArea, true);
  assert.equal(p3.protocol, 'v2');
  dom2.window.close();
});

test('v1 100% accuracy clicks correct option, compresses/restores skipAnim, and advances via onNext', async () => {
  const dom = makeDom();
  const { aa, emitted, selected, getNextCalls } = makeAnswerAreaV1({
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
  assert.equal(started.protocol, 'v1');
  assert.equal(started.answered, 1);
  assert.equal(started.correct, 1);
  assert.equal(started.wrong, 0);

  assert.deepEqual(emitted, [{ idx: 2, evType: 'click' }]);
  assert.deepEqual(selected, [2]);

  assert.equal(aa.bgTweenDuration, 0);
  assert.equal(aa.nextClickAnimDuration, 0.01);
  for (const opt of aa.options) assert.equal(opt.clickAnimDuration, 0.01);

  await sleep(160);
  assert.ok(getNextCalls() >= 1);
  assert.deepEqual(selected, [2, 0]);

  const stopped = JSON.parse(dom.window.eval(stopScript));
  assert.equal(stopped.running, false);
  assert.equal(stopped.answered, 2);
  assert.equal(aa.bgTweenDuration, 0.35);
  assert.equal(aa.nextClickAnimDuration, 0.5);
  assert.equal('__u366_bg' in aa, false);
  for (const opt of aa.options) {
    assert.equal(opt.clickAnimDuration, 0.25);
    assert.equal('__u366_click' in opt, false);
  }
  dom.window.close();
});

test('v1 0% accuracy intentionally clicks a wrong option', () => {
  const dom = makeDom();
  const { aa, emitted, selected } = makeAnswerAreaV1({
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
  dom.window.close();
});

test('v1 pauses when canAnswer() returns false, then resumes when true', async () => {
  const dom = makeDom();
  let allowAnswer = false;
  const { aa, selected } = makeAnswerAreaV1({
    wordId: 20,
    answerIndex: 3,
    questionStartMs: 9000,
    canAnswer: () => allowAnswer
  });
  installCocosMock(dom.window, [aa]);

  const started = JSON.parse(dom.window.eval(start100Script));
  assert.equal(started.answered, 0);
  assert.equal(started.lastError, 'cannot_answer');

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

test('v2 requests dictionary lookup, submits matched answer, advances on correct, skips WrongWordCard on wrong, and reuses learned cache', async () => {
  const dom = makeDom();
  const game = makeV2Game([
    {
      questionId: 'Q1',
      questionText: 'ruin',
      optionList: [{ optionId: 1, text: '废墟' }, { optionId: 2, text: '药' }],
      correctIdx: 0
    },
    {
      questionId: 'Q2',
      questionText: 'budget',
      optionList: [{ optionId: 1, text: '报告' }, { optionId: 2, text: '预算' }],
      correctIdx: 1
    },
    {
      questionId: 'Q3',
      questionText: 'budget',
      optionList: [{ optionId: 1, text: '预算' }, { optionId: 2, text: '苹果' }],
      correctIdx: 0
    }
  ]);
  installCocosMock(dom.window, [game.aa, game.wrongCard]);

  // Start controller: Q1 should immediately publish pendingLookup without clicking yet.
  const s0 = JSON.parse(dom.window.eval(start100Script));
  assert.equal(s0.inArea, true);
  assert.equal(s0.protocol, 'v2');
  assert.equal(s0.answered, 0);
  assert.ok(s0.pendingLookup);
  assert.equal(s0.pendingLookup.questionText, 'ruin');
  assert.deepEqual(s0.pendingLookup.options, ['废墟', '药']);

  // Push ed_db answer for Q1 (index 0 -> 废墟, correct).
  const s1 = JSON.parse(dom.window.eval(
    `JSON.stringify(window.__up366_auto_boat.provideAnswer(${JSON.stringify(s0.pendingLookup.qid)}, 0, 'ed_db'))`
  ));
  assert.equal(s1.answered, 1);
  assert.equal(s1.dictSource, 'ed_db');

  // Wait for fast tick to see nextBtn.interactable === true, count correct, call onNext(), and load Q2.
  await sleep(120);
  const s2 = JSON.parse(dom.window.eval(statusScript));
  assert.equal(s2.correct, 1);
  assert.equal(s2.wrong, 0);
  assert.ok(s2.pendingLookup);
  assert.equal(s2.pendingLookup.questionText, 'budget');

  // Simulate dictionary miss for Q2 (matchIndex = -1 -> picks index 0 '报告', which is wrong -> WrongWordCard opens).
  dom.window.eval(
    `window.__up366_auto_boat.provideAnswer(${JSON.stringify(s2.pendingLookup.qid)}, -1, 'miss', 0, 0)`
  );

  // Wait for tick to dismiss WrongWordCard (skipAnim=true), learn 'budget' -> '预算', report lastWrong once,
  // advance to Q3, and auto-answer Q3 using the in-page learned cache WITHOUT needing a dictionary lookup!
  await sleep(220);
  const s3 = JSON.parse(dom.window.eval(statusScript));
  assert.equal(game.getWrongDismissed(), 1);
  assert.equal(s3.answered, 3);
  assert.equal(s3.correct, 2);
  assert.equal(s3.wrong, 1);
  assert.equal(s3.dictSource, 'learned');
  assert.ok(s3.lastWrong, 'should report one-shot lastWrong diagnostic on WrongWordCard');
  assert.equal(s3.lastWrong.source, 'miss');
  assert.equal(s3.lastWrong.word, 'budget');
  assert.equal(s3.lastWrong.meaning, '预算');
  // Subsequent status call should clear one-shot lastWrong
  const s3After = JSON.parse(dom.window.eval(statusScript));
  assert.equal(s3After.lastWrong, null);
  assert.deepEqual(game.selected, [
    { qid: 'Q1', idx: 0, text: '废墟' },
    { qid: 'Q2', idx: 0, text: '报告' },
    { qid: 'Q3', idx: 0, text: '预算' }
  ]);

  const stopped = JSON.parse(dom.window.eval(stopScript));
  assert.equal(stopped.running, false);
  assert.equal(game.aa.bgTweenDuration, 0.35);
  dom.window.close();
});

test('v2 matchLearned does not false-match single-char distractors inside multi-char learned meanings', async () => {
  const dom = makeDom();
  const game = makeV2Game([
    {
      questionId: 'M1',
      questionText: 'market',
      optionList: [{ optionId: 1, text: '市场' }, { optionId: 2, text: '苹果' }],
      correctIdx: 0
    },
    {
      questionId: 'M2',
      questionText: 'market',
      optionList: [{ optionId: 1, text: '市' }, { optionId: 2, text: '预算' }],
      correctIdx: 1
    }
  ]);
  installCocosMock(dom.window, [game.aa, game.wrongCard]);

  const s0 = JSON.parse(dom.window.eval(start100Script));
  assert.ok(s0.pendingLookup);
  dom.window.eval(
    `window.__up366_auto_boat.provideAnswer(${JSON.stringify(s0.pendingLookup.qid)}, 0, 'ed_db', 2040, 0)`
  );

  // After M1 succeeds and advances to M2, '市' is NOT a full token in learned '市场',
  // so matchLearned must NOT auto-pick '市' and must instead request a dictionary lookup!
  await sleep(160);
  const s1 = JSON.parse(dom.window.eval(statusScript));
  assert.equal(s1.answered, 1);
  assert.ok(s1.pendingLookup, 'should defer to dictionary lookup instead of false single-char indexOf');
  assert.equal(s1.pendingLookup.questionId, 'M2');

  dom.window.eval(stopScript);
  dom.window.close();
});
