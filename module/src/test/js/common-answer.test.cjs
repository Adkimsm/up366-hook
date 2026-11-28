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

test('fills all 20 questions from the local XML sample', { skip: !process.env.UP366_COMMON_SCRIPTS }, () => {
  const dir = path.resolve(__dirname, '../../../build/generated-test-scripts');
  const sample = JSON.parse(fs.readFileSync(path.join(dir, 'sample-questions.json'), 'utf8'));
  const f = fixture({ sample });
  const result = f.fill(fs.readFileSync(path.join(dir, 'sample-fill.js'), 'utf8'));
  assert.equal(result.verified, 20);
  for (const q of sample) assert.equal(f.record[q.question_id].answers, q.expected);
  f.app.unmount();
});
