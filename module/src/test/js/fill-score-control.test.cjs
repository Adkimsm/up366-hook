const { test } = require('node:test');
const assert = require('node:assert/strict');
const fs = require('node:fs');
const path = require('node:path');
const { JSDOM } = require('jsdom');

const scriptDir = path.resolve(__dirname, '../../../build/generated-test-scripts');
const fillWrong2 = fs.readFileSync(path.join(scriptDir, 'fill-wrong-2.js'), 'utf8');
const fillWrong0 = fs.readFileSync(path.join(scriptDir, 'fill-wrong-0.js'), 'utf8');

function fixture() {
  const dom = new JSDOM(`
    <div id="first-wrap">
      <div question_id="Q1">
        <div class="u3-qst-opt" u3-opt-id="A">A</div>
        <div class="u3-qst-opt" u3-opt-id="B">B</div>
      </div>
    </div>
    <div class="swiper-slide">
      <div question_id="Q1">
        <div class="u3-qst-opt" u3-opt-id="A">A</div>
        <div class="u3-qst-opt" u3-opt-id="B">B</div>
        <div class="u3-qst-opt" u3-opt-id="C">C</div>
      </div>
      <div question_id="Q2">
        <div class="u3-qst-opt" u3-opt-id="A">A</div>
        <div class="u3-qst-opt" u3-opt-id="B">B</div>
        <div class="u3-qst-opt" u3-opt-id="C">C</div>
      </div>
      <div question_id="Q3">
        <div class="u3-qst-opt" u3-opt-id="A">A</div>
        <div class="u3-qst-opt" u3-opt-id="B">B</div>
        <div class="u3-qst-opt" u3-opt-id="C">C</div>
      </div>
      <div question_id="Q4">
        <div class="u3-qst-opt" u3-opt-id="A">A</div>
        <div class="u3-qst-opt" u3-opt-id="B">B</div>
        <div class="u3-qst-opt" u3-opt-id="D">D</div>
      </div>
    </div>
  `, { runScripts: 'outside-only' });

  dom.window.document.querySelectorAll('.u3-qst-opt').forEach(el => {
    el.addEventListener('click', () => el.classList.add('u3-selected'));
  });
  return dom;
}

test('fillScript with targetWrongCount=2 selects wrong options on exactly 2 questions and skips preview', () => {
  const dom = fixture();
  const res = JSON.parse(dom.window.eval(fillWrong2));
  assert.equal(res.filled, 4);
  assert.equal(res.wrong, 2);
  assert.equal(res.selected, 4);
  assert.equal(dom.window.document.querySelectorAll('#first-wrap .u3-selected').length, 0);

  const expected = { Q1: 'A', Q2: 'B', Q3: 'C', Q4: 'D' };
  let rightCount = 0;
  let wrongCount = 0;
  for (const [qid, ans] of Object.entries(expected)) {
    const sel = dom.window.document.querySelector(`.swiper-slide [question_id="${qid}"] .u3-selected`);
    assert.ok(sel, `${qid} should have a selected option`);
    if (sel.getAttribute('u3-opt-id') === ans) rightCount++;
    else wrongCount++;
  }
  assert.equal(rightCount, 2);
  assert.equal(wrongCount, 2);
  dom.window.close();
});

test('fillScript with targetWrongCount=0 answers all questions right', () => {
  const dom = fixture();
  const res = JSON.parse(dom.window.eval(fillWrong0));
  assert.equal(res.filled, 4);
  assert.equal(res.wrong, 0);
  assert.equal(dom.window.document.querySelector('.swiper-slide [question_id="Q1"] .u3-selected').getAttribute('u3-opt-id'), 'A');
  assert.equal(dom.window.document.querySelector('.swiper-slide [question_id="Q4"] .u3-selected').getAttribute('u3-opt-id'), 'D');
  dom.window.close();
});
