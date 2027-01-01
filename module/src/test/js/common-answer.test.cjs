const { test } = require('node:test');
const assert = require('node:assert/strict');
const fs = require('node:fs');
const path = require('node:path');
const vm = require('node:vm');
const { JSDOM } = require('jsdom');

const dom = new JSDOM('<div id="app"></div>', { runScripts: 'outside-only' });
for (const key of ['window', 'document', 'Element', 'SVGElement', 'Node']) global[key] = dom.window[key];
const vue = require('vue');
const { createApp, defineComponent, h, reactive, nextTick } = vue;
const script = fs.readFileSync(path.resolve(__dirname, '../../../build/generated-test-scripts/common-fill.js'), 'utf8');
const mixedScript = fs.readFileSync(path.resolve(__dirname, '../../../build/generated-test-scripts/common-fill-mixed.js'), 'utf8');
const translateScript = fs.readFileSync(path.resolve(__dirname, '../../../build/generated-test-scripts/common-fill-translate.js'), 'utf8');
const pickInvalidScript = fs.readFileSync(path.resolve(__dirname, '../../../build/generated-test-scripts/common-fill-pick-invalid.js'), 'utf8');

let clicks = 0;
const states = { DEFAULT: 0, CHECKED: 1, WRONG: 2, CORRECTED: 3, UNCHECKED_CORRECTED: 4 };
const Container = defineComponent({ setup: (_, { slots }) => () => h('div', [slots.default?.(), slots.quesCont?.()]) });
const RichText = defineComponent({ props: ['text'], setup: p => () => h('span', p.text) });
let ChoiceOption = defineComponent({
  name: 'ChoiceOption', __name: 'ChoiceOption', props: ['disable', 'content', 'state'], emits: ['click'],
  setup: (p, { emit }) => () => h('div', { class: 'choice-option' }, [h('div', {
    class: ['content', { checked: p.state === states.CHECKED }],
    onClick: () => { clicks++; if (!p.disable) emit('click'); }
  }, p.content)])
});
let SingleChoice = defineComponent({
  name: 'SingleChoice', __name: 'SingleChoice', props: ['questionObj', 'userStatus', 'resultData', 'isRandom'],
  emits: ['update:userStatus', 'qststatechange'],
  setup: (p, { emit }) => () => h('div', { class: 'single-choice' },
    (p.isRandom ? p.userStatus.randomOptionList : p.questionObj.options).map(o => h(ChoiceOption, {
      key: o.id, content: o.content, disable: p.resultData.result !== 0,
      state: p.userStatus.answers === o.id ? states.CHECKED : states.DEFAULT,
      onClick: () => emit('update:userStatus', { ...p.userStatus, answers: o.id })
    })))
});

// When supplied, exercise the actual downloaded SingleChoice and ChoiceOption component code.
if (process.env.UP366_COMMON_SCRIPTS) {
  const dir = process.env.UP366_COMMON_SCRIPTS;
  const modules = {};
  const sandbox = { self: { webpackChunkjc_general_answer_mobile: { push: chunk => Object.assign(modules, chunk[1]) } } };
  for (const file of ['single-choice.21e150f.js', '8765.bf90ee7.js']) {
    vm.runInNewContext(fs.readFileSync(path.join(dir, file), 'utf8'), sandbox);
  }
  const a = { pM: vue.defineComponent, EW: vue.computed, uX: vue.openBlock, Wv: vue.createBlock,
    CE: vue.createElementBlock, Lk: vue.createElementVNode, Q3: vue.createCommentVNode,
    k6: vue.withCtx, FK: vue.Fragment, pI: vue.renderList, eW: vue.createTextVNode, RG: vue.renderSlot };
  const deps = {
    21082: a, 68842: { ux: value => value, R1: vue.unref },
    21122: { v_: vue.toDisplayString, C4: vue.normalizeClass, Tr: vue.normalizeStyle },
    53153: { ws: states }, 80928: { HlW: { DEFAULT: 0 } },
    47929: { A: value => JSON.parse(JSON.stringify(value)) },
    79520: { C: { Default: 0, Thin: 1 } }, 82689: { A: RichText },
    51521: { A: Container }, 64780: { A: Container }, 75364: { j: { WholeView: 0 } }
  };
  function load(id) {
    if (deps[id]) return deps[id];
    if (!modules[id]) return {};
    const exports = {};
    const requireChunk = n => load(n);
    requireChunk.r = () => {};
    requireChunk.d = (target, getters) => Object.entries(getters).forEach(([k, get]) => Object.defineProperty(target, k, { get }));
    modules[id]({}, exports, requireChunk);
    return deps[id] = exports;
  }
  ChoiceOption = load(98765).A;
  deps[47662] = { A: ChoiceOption };
  SingleChoice = load(75627).default;
}

function fixture({ submitted = false, blocked = false, ignoreUpdates = false, ids = ['q1', 'q2', 'q3'], sample } = {}) {
  document.body.innerHTML = '<div id="app"></div>';
  const options = [{ id: 'A', content: 'Alpha' }, { id: 'B', content: 'Bravo' }];
  const questions = reactive(sample ? Object.fromEntries(sample.map(q => [q.question_id, q])) : Object.fromEntries(ids.map(id => [id, {
    question_id: id, question_type: 1, question_text: 'Question', question_score: 1,
    answer_text: '', knowledge: '', extend: '', options
  }])));
  const record = reactive(Object.fromEntries(Object.entries(questions).map(([id, q]) => [id, {
    answers: '', randomOptionList: [...q.options].reverse()
  }])));
  const view = defineComponent({
    props: ['questionMap', 'userStatusRecord', 'isSubmit'], emits: ['update-user-status'],
    setup: (p, { emit }) => () => h('div', [questions.q1 ? h(SingleChoice, {
      questionObj: questions.q1, userStatus: record.q1, resultData: { result: blocked ? 1 : 0 },
      isRandom: true, 'onUpdate:userStatus': status => emit('update-user-status', status, 'q1')
    }) : null])
  });
  const app = createApp({ render: () => h(view, {
    questionMap: new Map(Object.entries(questions)), userStatusRecord: record, isSubmit: submitted,
    onUpdateUserStatus: (status, id) => { if (!ignoreUpdates) record[id] = status; }
  }) });
  app.mount('#app');
  return { app, record, fill: (source = script) => JSON.parse(dom.window.eval(source)) };
}

test('matches option IDs after shuffling and fills virtualized questions through page events', async () => {
  const f = fixture();
  const first = f.fill();
  assert.equal(first.filled, 3);
  assert.equal(first.verified, 3);
  assert.equal(first.clickedOptions, 1);
  assert.equal(first.updated, 2);
  assert.equal(f.record.q1.answers, 'B');
  assert.equal(f.record.q2.answers, 'A');
  await nextTick();
  assert.ok(document.querySelector('.single-choice .content.checked'));
  const second = f.fill();
  assert.equal(second.verified, 3);
  assert.equal(second.clickedOptions, 0);
  assert.equal(second.updated, 0);
  f.app.unmount();
});

test('does not report success when the page does not save a selection', () => {
  const f = fixture({ ignoreUpdates: true });
  const result = f.fill();
  assert.equal(result.filled, 0);
  assert.equal(result.failed, 3);
  f.app.unmount();
});

test('does not click disabled choices or edit a submitted paper', () => {
  let f = fixture({ blocked: true });
  assert.equal(f.fill().blocked, 1);
  assert.equal(f.record.q1.answers, '');
  f.app.unmount();
  f = fixture({ submitted: true });
  assert.equal(f.fill().error, 'paper_already_submitted');
  assert.equal(f.record.q1.answers, '');
  f.app.unmount();
});

test('a different paper with unrelated question IDs is not modified', () => {
  const f = fixture({ ids: ['other'] });
  assert.equal(f.fill().error, 'common_answer_state_unavailable');
  assert.equal(f.record.other.answers, '');
  f.app.unmount();
});

test('fills fill-blank (single, slash alternatives, multi-blank), multi-choice, judge, and M-choose-N questions', () => {
  document.body.innerHTML = '<div id="app"></div>';
  const FillBlank = defineComponent({
    name: 'FillBlank', __name: 'FillBlank', props: ['questionObj', 'userStatus', 'resultData'],
    setup: () => () => h('div', { class: 'fill-blank' })
  });
  const PickNFromM = defineComponent({
    name: 'PickNFromM', __name: 'PickNFromM', props: ['questionObj', 'userStatus', 'resultData'],
    setup: () => () => h('div', { class: 'pick-n-from-m' })
  });
  const pickOptions = [
    { id: '1', flag: '1', content: '' }, { id: '2', flag: '1', content: '' },
    { id: '3', flag: '1', content: '' }, { id: '4', flag: '1', content: '' },
    { id: '5', flag: '1', content: '' },
    { id: 'A', flag: '2', content: 'Opt A' }, { id: 'B', flag: '2', content: 'Opt B' },
    { id: 'C', flag: '2', content: 'Opt C' }, { id: 'D', flag: '2', content: 'Opt D' },
    { id: 'E', flag: '2', content: 'Opt E' }, { id: 'F', flag: '2', content: 'Opt F' },
    { id: 'G', flag: '2', content: 'Opt G' }
  ];
  const questions = reactive({
    f1: { question_id: 'f1', question_type: 4, question_text: '{{1}} n. 传统', options: [{ id: '1', content: '' }] },
    f2: { question_id: 'f2', question_type: 4, question_text: '{{1}} n. 举止', options: [{ id: '1', content: '' }] },
    f3: { question_id: 'f3', question_type: 4, question_text: '{{1}} and {{2}}', options: [{ id: '1', content: '' }, { id: '2', content: '' }] },
    m1: { question_id: 'm1', question_type: 2, question_text: 'Pick two', options: [{ id: 'A', content: 'Alpha' }, { id: 'B', content: 'Bravo' }, { id: 'C', content: 'Charlie' }] },
    j1: { question_id: 'j1', question_type: 3, question_text: 'True or false?' },
    p1: { question_id: 'p1', question_type: 11, question_text: '{{1}} {{2}} {{3}} {{4}} {{5}}', options: pickOptions }
  });
  const record = reactive({
    f1: { questionId: 'f1', questionType: 4, answers: [{ id: 1, answer: '', timestamp: 0 }] },
    f2: { questionId: 'f2', questionType: 4, answers: [{ id: 1, answer: '', timestamp: 0 }] },
    f3: { questionId: 'f3', questionType: 4, answers: [{ id: 1, answer: '', timestamp: 0 }, { id: 2, answer: '', timestamp: 0 }] },
    m1: { questionId: 'm1', questionType: 2, answers: [] },
    j1: { questionId: 'j1', questionType: 3, answers: '', timestamp: 0 },
    p1: {
      questionId: 'p1', questionType: 11, timestamp: 0,
      answers: [
        { id: 5, answer: 'D', timestamp: 1 },
        { id: 1, answer: 'G', timestamp: 1 },
        { id: 2, answer: '', timestamp: 0 },
        { id: 3, answer: '', timestamp: 0 },
        { id: 4, answer: '', timestamp: 0 }
      ]
    }
  });
  const view = defineComponent({
    props: ['questionMap', 'userStatusRecord', 'isSubmit'], emits: ['update-user-status'],
    setup: (p) => () => h('div', [
      h(FillBlank, { questionObj: questions.f1, userStatus: record.f1, resultData: { result: -1 } }),
      h(PickNFromM, { questionObj: questions.p1, userStatus: record.p1, resultData: { result: -1 } })
    ])
  });
  const app = createApp({ render: () => h(view, {
    questionMap: new Map(Object.entries(questions)), userStatusRecord: record, isSubmit: false,
    onUpdateUserStatus: (status, id) => { record[id] = status; }
  }) });
  app.mount('#app');

  const first = JSON.parse(dom.window.eval(mixedScript));
  assert.equal(first.filled, 6);
  assert.equal(first.verified, 6);
  assert.equal(first.updated, 6);
  assert.equal(first.blocked, 0);
  assert.equal(first.failed, 0);
  assert.equal(record.f1.answers[0].answer, 'tradition');
  assert.equal(record.f2.answers[0].answer, 'behavior');
  assert.equal(record.f3.answers[0].answer, 'first');
  assert.equal(record.f3.answers[1].answer, 'second');
  assert.deepEqual(Array.from(record.m1.answers, x => x.answer), ['A', 'C']);
  assert.equal(record.j1.answers, 'T');
  assert.deepEqual(Array.from(record.p1.answers, x => ({ id: x.id, answer: x.answer })), [
    { id: 1, answer: 'D' }, { id: 2, answer: 'C' }, { id: 3, answer: 'B' },
    { id: 4, answer: 'F' }, { id: 5, answer: 'A' }
  ]);
  assert.ok(record.p1.answers.every(x => x.timestamp > 0));

  const second = JSON.parse(dom.window.eval(mixedScript));
  assert.equal(second.verified, 6);
  assert.equal(second.updated, 0);
  app.unmount();
});

test('blocks already-graded PickNFromM questions and rejects blank-slot or missing options', () => {
  document.body.innerHTML = '<div id="app"></div>';
  const PickNFromM = defineComponent({
    name: 'PickNFromM', __name: 'PickNFromM', props: ['questionObj', 'userStatus', 'resultData'],
    setup: () => () => h('div', { class: 'pick-n-from-m' })
  });
  const pickOptions = [
    { id: '1', flag: '1', content: '' },
    { id: 'A', flag: '2', content: 'Opt A' },
    { id: 'B', flag: '2', content: 'Opt B' },
    { id: 'C', flag: '2', content: 'Opt C' },
    { id: 'D', flag: '2', content: 'Opt D' },
    { id: 'F', flag: '2', content: 'Opt F' }
  ];
  const questions = reactive({
    p1: { question_id: 'p1', question_type: 11, question_text: '{{1}}', options: pickOptions },
    pBad: { question_id: 'pBad', question_type: 11, question_text: '{{1}}', options: pickOptions }
  });
  const record = reactive({
    p1: { questionId: 'p1', questionType: 11, answers: [{ id: 1, answer: '', timestamp: 0 }] },
    pBad: { questionId: 'pBad', questionType: 11, answers: [{ id: 1, answer: '', timestamp: 0 }] }
  });
  const view = defineComponent({
    props: ['questionMap', 'userStatusRecord', 'resultDataRecord', 'isSubmit'], emits: ['update-user-status'],
    setup: () => () => h('div', [
      h(PickNFromM, { questionObj: questions.p1, userStatus: record.p1, resultData: { result: 1 } }),
      h(PickNFromM, { questionObj: questions.pBad, userStatus: record.pBad, resultData: { result: -1 } })
    ])
  });
  const app = createApp({ render: () => h(view, {
    questionMap: new Map(Object.entries(questions)), userStatusRecord: record,
    resultDataRecord: { p1: { result: 1 }, pBad: { result: -1 } }, isSubmit: false,
    onUpdateUserStatus: (status, id) => { record[id] = status; }
  }) });
  app.mount('#app');

  const graded = JSON.parse(dom.window.eval(mixedScript));
  assert.equal(graded.blocked, 1);
  assert.equal(record.p1.answers[0].answer, '');

  const invalid = JSON.parse(dom.window.eval(pickInvalidScript));
  assert.equal(invalid.noOption, 1);
  assert.equal(invalid.updated, 0);
  assert.equal(record.pBad.answers[0].answer, '');
  app.unmount();
});

test('blocks already-graded fill-blank questions', () => {
  document.body.innerHTML = '<div id="app"></div>';
  const FillBlank = defineComponent({
    name: 'FillBlank', __name: 'FillBlank', props: ['questionObj', 'userStatus', 'resultData'],
    setup: () => () => h('div', { class: 'fill-blank' })
  });
  const questions = reactive({
    f1: { question_id: 'f1', question_type: 4, question_text: '{{1}}', options: [{ id: '1', content: '' }] }
  });
  const record = reactive({
    f1: { questionId: 'f1', questionType: 4, answers: [{ id: 1, answer: '', timestamp: 0 }] }
  });
  const view = defineComponent({
    props: ['questionMap', 'userStatusRecord', 'resultDataRecord', 'isSubmit'], emits: ['update-user-status'],
    setup: () => () => h('div', [h(FillBlank, {
      questionObj: questions.f1, userStatus: record.f1, resultData: { result: 1 }
    })])
  });
  const app = createApp({ render: () => h(view, {
    questionMap: new Map(Object.entries(questions)), userStatusRecord: record,
    resultDataRecord: { f1: { result: 1 } }, isSubmit: false,
    onUpdateUserStatus: (status, id) => { record[id] = status; }
  }) });
  app.mount('#app');

  const result = JSON.parse(dom.window.eval(mixedScript));
  assert.equal(result.blocked, 1);
  assert.equal(record.f1.answers[0].answer, '');
  app.unmount();
});

test('fills mounted and virtualized translate-sentence, sentence-rewriting, dictation, and ask-answer questions', async () => {
  document.body.innerHTML = '<div id="app"></div>';
  const canvasValues = {};
  const U3H5Textarea = defineComponent({
    name: 'U3H5Textarea', __name: 'U3H5Textarea', props: ['value', 'questionKey'], emits: ['change', 'update:value'],
    setup(p, { expose }) {
      expose({ setValue: val => { canvasValues[p.questionKey] = val; } });
      return () => h('div', { class: 'h5-textarea' }, p.value);
    }
  });
  const RewriteRichText = defineComponent({
    name: 'RichText', __name: 'RichText', props: ['blankOptionList'], emits: ['change'],
    setup: p => () => h('div', { class: 'rewrite-rich-text' }, p.blankOptionList?.[0]?.value || '')
  });
  // Mirrors real TranslateSentence/SentenceDictation: local ref initializes on mount and only clears on "".
  function makeTextareaQuestion(compName) {
    return defineComponent({
      name: compName, __name: compName, props: ['questionObj', 'userStatus', 'resultData', 'markStatus'],
      emits: ['update:userStatus'],
      setup(p, { emit }) {
        const local = vue.ref((p.userStatus.answers[0] && p.userStatus.answers[0].answer) || '');
        return () => h('div', { class: compName }, [h(U3H5Textarea, {
          value: local.value,
          questionKey: p.questionObj.question_id,
          onChange: payload => {
            local.value = payload.value;
            emit('update:userStatus', {
              ...p.userStatus,
              answers: [{ id: 1, answer: payload.value, timestamp: Date.now() }]
            });
          }
        })]);
      }
    });
  }
  const TranslateSentence = makeTextareaQuestion('TranslateSentence');
  const SentenceDictation = makeTextareaQuestion('SentenceDictation');
  const SentenceRewriting = defineComponent({
    name: 'SentenceRewriting', __name: 'SentenceRewriting', props: ['questionObj', 'userStatus', 'resultData', 'markStatus'],
    emits: ['update:userStatus'],
    setup(p, { emit }) {
      const local = vue.ref((p.userStatus.answers[0] && p.userStatus.answers[0].answer) || '');
      return () => h('div', { class: 'SentenceRewriting' }, [h(RewriteRichText, {
        blankOptionList: [{ value: local.value }],
        onChange: (_opt, val) => {
          local.value = val;
          emit('update:userStatus', {
            ...p.userStatus,
            answers: [{ id: 1, answer: val, timestamp: Date.now() }]
          });
        }
      })]);
    }
  });

  const questions = reactive({
    t1: { question_id: 't1', question_type: 15, question_text: '翻译1' },
    t2: { question_id: 't2', question_type: 15, question_text: '翻译2' },
    t3: { question_id: 't3', question_type: 15, question_text: '翻译3' },
    r1: { question_id: 'r1', question_type: 16, question_text: '改写1' },
    c1: { question_id: 'c1', question_type: 19, question_text: '篇章默写1' },
    d1: { question_id: 'd1', question_type: 20, question_text: '句子默写1' },
    a1: { question_id: 'a1', question_type: 7, question_text: '问答1' }
  });
  const record = reactive({
    t1: { questionId: 't1', questionType: 15, answers: [{ id: 1, answer: '', timestamp: 0 }] },
    t2: { questionId: 't2', questionType: 15, answers: [{ id: 1, answer: '', timestamp: 0 }] },
    t3: { questionId: 't3', questionType: 15, answers: [{ id: 1, answer: '', timestamp: 0 }] },
    r1: { questionId: 'r1', questionType: 16, answers: [{ id: 1, answer: '', timestamp: 0 }] },
    c1: { questionId: 'c1', questionType: 19, answers: [{ id: 1, answer: '', timestamp: 0 }] },
    d1: { questionId: 'd1', questionType: 20, answers: [{ id: 1, answer: '', timestamp: 0 }] },
    a1: { questionId: 'a1', questionType: 7, answers: '', timestamp: 0 }
  });
  const view = defineComponent({
    props: ['questionMap', 'userStatusRecord', 'isSubmit'], emits: ['update-user-status'],
    setup: (p, { emit }) => () => h('div', [
      h(TranslateSentence, {
        questionObj: questions.t1, userStatus: record.t1, resultData: { result: -1 }, markStatus: 0,
        'onUpdate:userStatus': status => emit('update-user-status', status, 't1')
      }),
      h(SentenceRewriting, {
        questionObj: questions.r1, userStatus: record.r1, resultData: { result: -1 }, markStatus: 0,
        'onUpdate:userStatus': status => emit('update-user-status', status, 'r1')
      }),
      h(SentenceDictation, {
        questionObj: questions.d1, userStatus: record.d1, resultData: { result: -1 }, markStatus: 0,
        'onUpdate:userStatus': status => emit('update-user-status', status, 'd1')
      })
    ])
  });
  const app = createApp({ render: () => h(view, {
    questionMap: new Map(Object.entries(questions)), userStatusRecord: record, isSubmit: false,
    onUpdateUserStatus: (status, id) => { record[id] = status; }
  }) });
  app.mount('#app');

  const first = JSON.parse(dom.window.eval(translateScript));
  assert.equal(first.filled, 7);
  assert.equal(first.verified, 7);
  assert.equal(first.updated, 7);
  assert.equal(first.blocked, 0);
  assert.equal(first.failed, 0);
  assert.equal(record.t1.answers[0].answer, 'When reports came into London Zoo.');
  assert.equal(record.t2.answers[0].answer, 'Not only had the poor man been arrested, but he had been sent to prison as well.');
  assert.equal(record.t3.answers[0].answer, 'It seems that cats fall safely.');
  assert.equal(record.r1.answers[0].answer, 'He decided to leave early.');
  assert.equal(record.c1.answers[0].answer, 'Chapter text one.');
  assert.equal(record.d1.answers[0].answer, 'Listen carefully.');
  assert.equal(record.a1.answers, 'Because it rained.');
  assert.equal(canvasValues.t1, 'When reports came into London Zoo.');
  assert.equal(canvasValues.d1, 'Listen carefully.');
  await nextTick();
  assert.equal(document.querySelector('.TranslateSentence .h5-textarea').textContent, 'When reports came into London Zoo.');
  assert.equal(document.querySelector('.SentenceRewriting .rewrite-rich-text').textContent, 'He decided to leave early.');
  assert.equal(document.querySelector('.SentenceDictation .h5-textarea').textContent, 'Listen carefully.');

  const second = JSON.parse(dom.window.eval(translateScript));
  assert.equal(second.filled, 7);
  assert.equal(second.verified, 7);
  assert.equal(second.updated, 0);
  app.unmount();
});

test('blocks graded or marking translate-sentence questions', () => {
  document.body.innerHTML = '<div id="app"></div>';
  const TranslateSentence = defineComponent({
    name: 'TranslateSentence', __name: 'TranslateSentence', props: ['questionObj', 'userStatus', 'resultData', 'markStatus'],
    setup: () => () => h('div', { class: 'TranslateSentence' })
  });
  const questions = reactive({
    t1: { question_id: 't1', question_type: 15, question_text: '已批改' },
    t2: { question_id: 't2', question_type: 15, question_text: '批改中' }
  });
  const record = reactive({
    t1: { questionId: 't1', questionType: 15, answers: [{ id: 1, answer: '', timestamp: 0 }] },
    t2: { questionId: 't2', questionType: 15, answers: [{ id: 1, answer: '', timestamp: 0 }] }
  });
  const view = defineComponent({
    props: ['questionMap', 'userStatusRecord', 'resultDataRecord', 'isSubmit'], emits: ['update-user-status'],
    setup: () => () => h('div', [
      h(TranslateSentence, { questionObj: questions.t1, userStatus: record.t1, resultData: { result: 1 }, markStatus: 0 }),
      h(TranslateSentence, { questionObj: questions.t2, userStatus: record.t2, resultData: { result: -1 }, markStatus: 1 })
    ])
  });
  const app = createApp({ render: () => h(view, {
    questionMap: new Map(Object.entries(questions)), userStatusRecord: record,
    resultDataRecord: { t1: { result: 1 }, t2: { result: -1 } }, isSubmit: false,
    onUpdateUserStatus: (status, id) => { record[id] = status; }
  }) });
  app.mount('#app');

  const result = JSON.parse(dom.window.eval(translateScript));
  assert.equal(result.blocked, 2);
  assert.equal(record.t1.answers[0].answer, '');
  assert.equal(record.t2.answers[0].answer, '');
  app.unmount();
});

test('fills all 20 questions from the local XML sample', { skip: !process.env.UP366_COMMON_SCRIPTS }, () => {
  const dir = path.resolve(__dirname, '../../../build/generated-test-scripts');
  const sample = JSON.parse(fs.readFileSync(path.join(dir, 'sample-questions.json'), 'utf8'));
  const f = fixture({ sample });
  const result = f.fill(fs.readFileSync(path.join(dir, 'sample-fill.js'), 'utf8'));
  assert.equal(result.verified, 20);
  for (const q of sample) assert.equal(f.record[q.question_id].answers, q.expected);
  f.app.unmount();
});
