package io.github.adkimsm.up366.hook;

/**
 * Self-contained ES5 page scripts for the independent Word PK automation. Kept free of Android
 * types so the generated JavaScript can be unit-tested in Java and executed directly in Node/JSDOM.
 *
 * <p>Supports:
 * <ul>
 *   <li>Choice PK ({@code .u3-pk-core}): reads {@code vm.chineseAnswer.text} / {@code vm.word.en}
 *       directly from the Vue 2 component instance, with {@code word.cn} / {@code displayedMeaning}
 *       fallback, safe CSS animation compression and parent {@code page.isPlus} /
 *       {@code vm.showToastWrong} early dismissal.</li>
 *   <li>Spelling PK ({@code .u3-spell}): reads {@code vm.charList[vm.curIndex]} directly from
 *       {@code SpellpkCore} (with {@code .u3-spell__complex-content} + greedy DFS fallback),
 *       compresses {@code .is-clicked/.is-wrong/.is-moving} animations and accelerates
 *       {@code page.isPlus}.</li>
 *   <li>Defense-in-depth page-level {@code fetch}/{@code XMLHttpRequest} submit-time rewrite for
 *       {@code wordsbtl/student/submit} (including {@code /submit/practice} for wrong-word PK) and
 *       {@code word-king/submit} when armed.</li>
 * </ul>
 */
final class WordPkScripts {
    static final String CONTROLLER_KEY = "__up366_word_pk";
    static final String SKIP_STYLE_ID = "up366-pk-skip-style";
    private static final String WORD_PK_BOOK_ID = "0156577c1fc3ebed47b6f91f8cb978dd";

    /** Matches local Word PK pages (regular PK, 错题本单词 PK, and 词王争霸). */
    static boolean isWordPkPageUrl(String url) {
        if (url == null || url.isEmpty()) return false;
        String lower = url.toLowerCase(java.util.Locale.US);
        if (!lower.startsWith("file://")) return false;
        if (lower.contains("/flipbook/" + WORD_PK_BOOK_ID + "/study.html")) return true;
        int hash = lower.indexOf("/study.html#");
        if (hash < 0) return false;
        String route = lower.substring(hash);
        return route.contains("personalpk")
                || route.contains("pking")
                || route.contains("pk-index")
                || route.contains("ciilin-hegemony");
    }

    static final class Options {
        final boolean skipAnim;
        final int accuracy;
        final int intervalMs;
        final boolean disguiseEnabled;
        final int disguiseSeconds;

        Options(boolean skipAnim, int accuracy, int intervalMs,
                boolean disguiseEnabled, int disguiseSeconds) {
            this.skipAnim = skipAnim;
            this.accuracy = Math.max(0, Math.min(100, accuracy));
            this.intervalMs = Math.max(0, Math.min(60_000, intervalMs));
            this.disguiseEnabled = disguiseEnabled;
            this.disguiseSeconds = Math.max(0, Math.min(86_400, disguiseSeconds));
        }

        String toJsObject() {
            return "{skipAnim:" + skipAnim
                    + ",accuracy:" + accuracy
                    + ",intervalMs:" + intervalMs
                    + ",disguiseEnabled:" + disguiseEnabled
                    + ",disguiseSeconds:" + disguiseSeconds + "}";
        }
    }

    private WordPkScripts() {}

    /** Read-only probe to locate the active Word PK WebView (both in-game and pre-start lobby). */
    static String probeScript() {
        return "(function(){try{"
                + "function vis(el){if(!el)return false;"
                + "var s=window.getComputedStyle?getComputedStyle(el):null;"
                + "if(s&&(s.display==='none'||s.visibility==='hidden'))return false;"
                + "var r=el.getBoundingClientRect();return r.width>0&&r.height>0;}"
                + "function anyVis(sel){var ns=document.querySelectorAll(sel);"
                + "for(var i=0;i<ns.length;i++){if(vis(ns[i]))return true;}return false;}"
                + "var choice=anyVis('.u3-pk-core');"
                + "var spell=anyVis('.u3-spell');"
                + "var pkShell=!!(document.querySelector('#app.word,.word-pk,.u3-page-index,"
                + ".u3-page-pking,.u3-page-personal-pk,.u3-pk-count,.u3-spell-pk-count'));"
                + "var c=window." + CONTROLLER_KEY + ";"
                + "var href='';try{href=location.href;}catch(e){}"
                + "var b=0;try{b=Math.min((document.body&&document.body.textContent"
                + "?document.body.textContent.length:0),20000);}catch(e){}"
                + "return JSON.stringify({href:href,choice:choice,spell:spell,pkShell:pkShell,"
                + "bodyLen:b,running:!!(c&&c.state&&c.state.running),"
                + "mode:(c&&c.state&&c.state.mode)||'',"
                + "answered:(c&&c.state&&c.state.answered)||0});"
                + "}catch(e){return JSON.stringify({error:String(e&&e.message||e)});}})()";
    }

    /** Installs (idempotently) and starts the in-page Word PK controller with {@code options}. */
    static String startScript(Options options) {
        Options safe = options == null ? new Options(true, 100, 50, true, 0) : options;
        return "(function(){try{"
                + "var cfg=" + safe.toJsObject() + ";"
                + "var KEY='" + CONTROLLER_KEY + "';"
                + "var STYLE_ID='" + SKIP_STYLE_ID + "';"
                + "if(window[KEY]&&typeof window[KEY].start==='function'){"
                + "return JSON.stringify(window[KEY].start(cfg));}"

                + "var SKIP_CSS=["
                + "'.u3-pk-core__word.is-animation-scale{-webkit-animation-duration:.03s!important;animation-duration:.03s!important;}',"
                + "'.u3-pk-core__icon.icon-enter-active,.u3-pk-core__icon.icon-leave-active{-webkit-transition-duration:.12s!important;transition-duration:.12s!important;}',"
                + "'.u3-pk-core__toast.toast-enter-active,.u3-pk-core__toast.toast-leave-active,.u3-page-pking__plus.plus-enter-active,.u3-page-pking__plus.plus-leave-active{-webkit-transition-duration:.03s!important;transition-duration:.03s!important;}',"
                + "'.u3-spell__answer-right.is-clicked,.u3-spell__answer-right.is-wrong{-webkit-animation-duration:.03s!important;animation-duration:.03s!important;}',"
                + "'.u3-spell__answer-right.is-moving{-webkit-transition-duration:.03s!important;transition-duration:.03s!important;}'"
                + "].join('\\n');"

                + "var TICK_MS=100,TICK_FAST_MS=40,SPEEDUP_SETTLE_MS=100;"
                + "var state={running:false,mode:'waiting',timer:null,answered:0,correct:0,wrong:0,failed:0,"
                + "lastAction:'',lastError:'',lastKey:'',pendingKey:'',pendingAt:0,blockedKey:'',blockedAt:0,"
                + "awaitKey:'',awaitAt:0,speedAt:0,warnedKey:'',"
                + "spellLastKey:'',spellLastAt:0,spellPendingKey:'',spellPendingAt:0,"
                + "spellWordDecisionKey:'',spellWordWantCorrect:true,spellAwaitAt:0,spellSpeedAt:0,"
                + "fallbackWordKey:'',fallbackSeq:null,fallbackIdx:0,fallbackWaitBlank:null,fallbackWaitAt:0,"
                + "submitRewrites:0};"
                + "var activeCfg=cfg;"

                + "function now(){return Date.now();}"
                + "function removeHtmlStyles(t){return String(t||'').replace(/style=\"[^\"]*\"/g,'').replace(/<[^>]*>/g,'');}"
                + "function textOf(v){if(v===null||v===undefined)return '';var t=String(v);"
                + "if(t.indexOf('<')!==-1||t.indexOf('&')!==-1){var d=document.createElement('div');d.innerHTML=t;t=d.textContent||d.innerText||'';}"
                + "return t.replace(/\\u00a0/g,' ').replace(/[\\s\\u3000]+/g,' ').trim();}"
                + "function sameText(a,b){return textOf(removeHtmlStyles(a))===textOf(removeHtmlStyles(b));}"
                + "function isVisible(el){if(!el)return false;"
                + "var s=window.getComputedStyle?getComputedStyle(el):null;"
                + "if(s&&(s.display==='none'||s.visibility==='hidden'))return false;"
                + "var r=el.getBoundingClientRect();return r.width>0&&r.height>0;}"
                + "function findVisible(sel){var ns=document.querySelectorAll(sel);"
                + "for(var i=0;i<ns.length;i++){if(isVisible(ns[i]))return ns[i];}return null;}"

                + "function applySkipStyle(on){var ex=document.getElementById(STYLE_ID);"
                + "if(!on){if(ex&&ex.parentNode)ex.parentNode.removeChild(ex);return;}"
                + "if(ex)return;var st=document.createElement('style');st.id=STYLE_ID;st.textContent=SKIP_CSS;"
                + "(document.head||document.documentElement).appendChild(st);}"

                + "function findPageVm(vm){var node=vm;for(var i=0;i<6&&node;i++){node=node.$parent;"
                + "if(!node)return null;if(node.isPlus!==undefined&&typeof node.next==='function')return node;}return null;}"

                + "function speedUpChoice(vm){if(!activeCfg.skipAnim||!state.awaitKey)return;"
                + "if(now()-state.awaitAt>15000){state.awaitKey='';state.speedAt=0;return;}"
                + "var target='',page=null;"
                + "if(vm.isWrong){if(!vm.showToastWrong){state.speedAt=0;return;}target='toast';}"
                + "else{if(vm.curIndex!==-1||vm.isAnimationScale||vm.isAnimationPop){state.speedAt=0;return;}"
                + "page=findPageVm(vm);if(!page||!page.isPlus){state.speedAt=0;return;}target='plus';}"
                + "if(!state.speedAt){state.speedAt=now();return;}"
                + "if(now()-state.speedAt<SPEEDUP_SETTLE_MS)return;"
                + "state.awaitKey='';state.speedAt=0;"
                + "if(target==='toast'){try{vm.showToastWrong=false;}catch(e){}}"
                + "else{if(page.timer){try{clearTimeout(page.timer);}catch(e){}page.timer=null;}"
                + "try{page.isPlus=false;}catch(e){}}}"

                + "function speedUpSpell(vm){if(!activeCfg.skipAnim||!state.spellAwaitAt)return;"
                + "if(now()-state.spellAwaitAt>15000){state.spellAwaitAt=0;state.spellSpeedAt=0;return;}"
                + "var page=findPageVm(vm);if(!page||!page.isPlus){state.spellSpeedAt=0;return;}"
                + "if(!state.spellSpeedAt){state.spellSpeedAt=now();return;}"
                + "if(now()-state.spellSpeedAt<SPEEDUP_SETTLE_MS)return;"
                + "state.spellAwaitAt=0;state.spellSpeedAt=0;"
                + "if(page.timer){try{clearTimeout(page.timer);}catch(e){}page.timer=null;}"
                + "try{page.isPlus=false;}catch(e){}}"

                + "function displayedMeaning(v){if(v===null||v===undefined)return '';var t=String(v);if(!t)return '';"
                + "var np=t.replace(/[(（][^)）]*[)）]/g,'');var first=(np.split(/[;；,，]/)[0]||'').trim();"
                + "var chosen=/[\\u4e00-\\u9fff]/.test(first)?first:t.trim();"
                + "return chosen.replace(/phr\\./g,'').replace(/phrase/gi,'').trim();}"

                + "function findChoiceVm(root){var el=root;while(el){if(el.__vue__&&el.__vue__.word)return el.__vue__;el=el.parentElement;}return null;}"
                + "function getChoiceCandidates(vm){var word=vm&&vm.word?vm.word:{};var out=[],seen={};"
                + "function add(v){var t=textOf(v);if(!t||seen[t])return;seen[t]=true;out.push(t);}"
                + "if(vm.en2cn){if(vm.chineseAnswer&&vm.chineseAnswer.text)add(vm.chineseAnswer.text);"
                + "var fs=[word.cn,word.paraphrase,word.meaning,word.definition];"
                + "for(var i=0;i<fs.length;i++){add(fs[i]);add(displayedMeaning(textOf(fs[i])));}}"
                + "else{var es=[word.en,word.entry,word.word];for(var j=0;j<es.length;j++)add(es[j]);}"
                + "return out;}"

                + "function matchesAny(text,cands){for(var i=0;i<cands.length;i++){if(sameText(text,cands[i]))return true;}return false;}"
                + "function clickChoiceAnswer(root,ans){var ws=root.querySelectorAll('.u3-pk-core__word');"
                + "for(var i=0;i<ws.length;i++){if(sameText(ws[i].textContent,ans)){ws[i].click();return true;}}"
                + "var ts=root.querySelectorAll('.u3-pk-core__text');"
                + "for(var j=0;j<ts.length;j++){if(sameText(ts[j].textContent,ans)){(ts[j].parentNode||ts[j]).click();return true;}}"
                + "return false;}"
                + "function clickChoiceWrong(root,cands){var pool=[],ws=root.querySelectorAll('.u3-pk-core__word'),i;"
                + "for(i=0;i<ws.length;i++){if(isVisible(ws[i])&&!matchesAny(ws[i].textContent,cands))pool.push(ws[i]);}"
                + "if(!pool.length){var ts=root.querySelectorAll('.u3-pk-core__text');"
                + "for(i=0;i<ts.length;i++){if(isVisible(ts[i])&&!matchesAny(ts[i].textContent,cands))pool.push(ts[i].parentNode||ts[i]);}}"
                + "if(!pool.length)return null;var target=pool[Math.floor(Math.random()*pool.length)];"
                + "var label=textOf(target.textContent);target.click();return label;}"

                + "function tickChoice(root){state.mode='choice';"
                + "var vm=findChoiceVm(root);if(!vm){state.lastError='choice_vm_missing';return;}"
                + "speedUpChoice(vm);if(vm.disabled)return;"
                + "var cands=getChoiceCandidates(vm);if(!cands.length){state.lastError='choice_answer_empty';return;}"
                + "var cnEl=root.querySelector('.u3-pk-core__cn');var qTxt=cnEl?textOf(cnEl.innerHTML):'';"
                + "var upd=vm.updateLocation!==undefined?String(vm.updateLocation):'';"
                + "var key=upd+'|'+qTxt+'|'+cands.join('\\u0001');if(key===state.lastKey)return;"
                + "var blocked=!!vm.clickFlag||(typeof vm.curIndex==='number'&&vm.curIndex>=0);"
                + "if(blocked){if(state.blockedKey!==key){state.blockedKey=key;state.blockedAt=now();}"
                + "if(now()-state.blockedAt<2500)return;}else{state.blockedKey='';}"
                + "if(state.pendingKey!==key){state.pendingKey=key;state.pendingAt=now();}"
                + "if(now()-state.pendingAt<activeCfg.intervalMs)return;"
                + "state.pendingKey='';state.lastKey=key;state.lastError='';"
                + "var wantCorrect=Math.random()*100<activeCfg.accuracy;"
                + "if(!wantCorrect){var wt=clickChoiceWrong(root,cands);if(wt!==null){"
                + "state.answered++;state.wrong++;state.warnedKey='';state.awaitKey=key;state.awaitAt=now();"
                + "state.lastAction='choice_wrong';return;}}"
                + "for(var i=0;i<cands.length;i++){if(clickChoiceAnswer(root,cands[i])){"
                + "state.answered++;state.correct++;state.warnedKey='';state.awaitKey=key;state.awaitAt=now();"
                + "state.lastAction='choice_ok';return;}}"
                + "state.failed++;state.lastKey='';if(state.warnedKey!==key){state.warnedKey=key;state.lastError='choice_option_unmatched';}}"

                + "function findSpellVm(root){var el=root;while(el){var v=el.__vue__;"
                + "if(v&&(Array.isArray(v.charList)||Array.isArray(v.myWordList)||Array.isArray(v.wordList)))return v;"
                + "el=el.parentElement;}return null;}"
                + "function unwrapRef(refVal){if(!refVal)return null;return Array.isArray(refVal)?refVal[0]:refVal;}"
                + "function findSpellFragEl(root,vm,expected){if(vm&&vm.$refs&&expected&&expected.ref){"
                + "var refEl=unwrapRef(vm.$refs[expected.ref]);if(refEl&&isVisible(refEl))return refEl;}"
                + "var els=root.querySelectorAll('.u3-spell__answer-right');"
                + "for(var i=0;i<els.length;i++){if(isVisible(els[i])&&textOf(els[i].textContent)===textOf(expected.value))return els[i];}"
                + "return null;}"
                + "function findSpellWrongEl(root,expectedValue){var pool=[],els=root.querySelectorAll('.u3-spell__answer-right');"
                + "for(var i=0;i<els.length;i++){if(isVisible(els[i])&&textOf(els[i].textContent)!==textOf(expectedValue))pool.push(els[i]);}"
                + "if(!pool.length)return null;return pool[Math.floor(Math.random()*pool.length)];}"
                + "function isLastCharOfWord(vm,idx){if(!Array.isArray(vm.lastCharIndexList))return false;"
                + "return vm.lastCharIndexList.indexOf(idx)!==-1;}"

                + "function normSpell(s){return String(s||'').toLowerCase().replace(/[\\s.\\-_,;:!?']/g,'');}"
                + "function dfsFragments(rem,frags,path,used){if(!rem.length)return path;"
                + "var order=[];for(var i=0;i<frags.length;i++){if(!used[i])order.push(i);}"
                + "order.sort(function(a,b){return frags[b].norm.length-frags[a].norm.length;});"
                + "for(var k=0;k<order.length;k++){var idx=order[k],f=frags[idx];"
                + "if(f.norm&&rem.indexOf(f.norm)===0){used[idx]=true;"
                + "var res=dfsFragments(rem.slice(f.norm.length),frags,path.concat([f]),used);"
                + "if(res)return res;used[idx]=false;}}return null;}"

                + "function tickSpellFallback(root){"
                + "var cns=root.querySelectorAll('.u3-spell__word-cn'),activeIdx=-1,i;"
                + "for(i=0;i<cns.length;i++){if(cns[i].classList.contains('is-active')){activeIdx=i;break;}}"
                + "if(activeIdx<0){var ab=root.querySelector('.u3-spell__fill-blank.is-active');"
                + "var fls=root.querySelectorAll('.u3-spell__fill-list');"
                + "for(i=0;i<fls.length;i++){if(ab&&fls[i].contains(ab)){activeIdx=i;break;}}}"
                + "if(activeIdx<0)activeIdx=0;"
                + "var comps=root.querySelectorAll('.u3-spell__complex-content');"
                + "var ans=comps.length>activeIdx?textOf(comps[activeIdx].textContent):'';"
                + "if(!ans){state.lastError='spell_answer_missing';return;}"
                + "var curBlank=root.querySelector('.u3-spell__fill-blank.is-active');"
                + "if(state.fallbackWaitBlank&&curBlank===state.fallbackWaitBlank&&now()-state.fallbackWaitAt<2000)return;"
                + "state.fallbackWaitBlank=null;"
                + "var wordKey='fb:'+activeIdx+':'+ans;"
                + "if(state.fallbackWordKey!==wordKey||!state.fallbackSeq){"
                + "var fls2=root.querySelectorAll('.u3-spell__fill-list'),filled='';"
                + "if(fls2.length>activeIdx){var bs=fls2[activeIdx].querySelectorAll('.u3-spell__fill-blank');"
                + "for(i=0;i<bs.length;i++){var bt=textOf(bs[i].textContent);if(bt)filled+=bt;}}"
                + "var target=normSpell(ans),fNorm=normSpell(filled);"
                + "if(fNorm&&target.indexOf(fNorm)===0&&fNorm.length<target.length)target=target.slice(fNorm.length);"
                + "var frags=[],cols=root.querySelectorAll('.u3-spell__answer-col');"
                + "for(i=0;i<cols.length;i++){var r=cols[i].querySelector('.u3-spell__answer-right');"
                + "if(r&&isVisible(r)){var tx=textOf(r.textContent);if(tx)frags.push({text:tx,norm:normSpell(tx),el:r});}}"
                + "var seq=dfsFragments(target,frags,[],{});if(!seq){state.lastError='spell_dfs_failed';return;}"
                + "state.fallbackWordKey=wordKey;state.fallbackSeq=seq;state.fallbackIdx=0;"
                + "state.spellPendingAt=now();}"
                + "if(now()-state.spellPendingAt<activeCfg.intervalMs)return;"
                + "var stepFrag=state.fallbackSeq[state.fallbackIdx];if(!stepFrag||!stepFrag.el){state.fallbackSeq=null;return;}"
                + "state.fallbackWaitBlank=curBlank;state.fallbackWaitAt=now();state.spellPendingAt=now();"
                + "stepFrag.el.click();state.fallbackIdx++;"
                + "if(state.fallbackIdx>=state.fallbackSeq.length){state.answered++;state.correct++;"
                + "state.lastAction='spell_fb_ok';state.fallbackSeq=null;state.fallbackWordKey='';}}"

                + "function tickSpell(root){state.mode='spell';"
                + "var vm=findSpellVm(root);if(vm)speedUpSpell(vm);"
                + "if(!vm||!Array.isArray(vm.charList)||!vm.charList.length){tickSpellFallback(root);return;}"
                + "if(vm.isHanding)return;"
                + "var idx=typeof vm.curIndex==='number'?vm.curIndex:-1;"
                + "if(idx<0||idx>=vm.charList.length)return;"
                + "var expected=vm.charList[idx];if(!expected||!expected.value)return;"
                + "var key='sp:'+idx+':'+expected.value+':'+(vm.wordIndex||0)+':'+vm.charList.length;"
                + "if(key===state.spellLastKey&&now()-state.spellLastAt<1500)return;"
                + "if(state.spellPendingKey!==key){state.spellPendingKey=key;state.spellPendingAt=now();}"
                + "if(now()-state.spellPendingAt<activeCfg.intervalMs)return;"
                + "state.spellPendingKey='';state.lastError='';"
                + "var wordId=(vm.wordIndex||0)+':'+(expected.word&&expected.word.en?expected.word.en:idx);"
                + "if(state.spellWordDecisionKey!==wordId){state.spellWordDecisionKey=wordId;"
                + "state.spellWordWantCorrect=Math.random()*100<activeCfg.accuracy;}"
                + "var target=null,usedWrong=false;"
                + "if(!state.spellWordWantCorrect&&expected.indexOfWord===0){"
                + "target=findSpellWrongEl(root,expected.value);if(target)usedWrong=true;}"
                + "if(!target)target=findSpellFragEl(root,vm,expected);"
                + "if(!target){state.failed++;state.lastError='spell_frag_unmatched';return;}"
                + "state.spellLastKey=key;state.spellLastAt=now();target.click();"
                + "if(isLastCharOfWord(vm,idx)){"
                + "state.answered++;if(state.spellWordWantCorrect&&!usedWrong){state.correct++;state.lastAction='spell_ok';}"
                + "else{state.wrong++;state.lastAction='spell_wrong';}"
                + "state.spellAwaitAt=now();}}"

                + "function restoreAutomationHooks(){try{var H=window.__up366_hooks;if(!H)return;"
                + "H.active=false;"
                + "if(H.st)window.setTimeout=H.st;if(H.si)window.setInterval=H.si;"
                + "if(H.dn)Date.now=H.dn;"
                + "try{if(H.pn&&window.performance)window.performance.now=H.pn;}catch(e){}"
                + "delete window.__up366_hooks;}catch(e){}}"

                + "function isPkSubmitUrl(u){if(!u)return false;var l=String(u).toLowerCase();"
                + "if(l.indexOf('word-king/submit')!==-1)return true;"
                + "return l.indexOf('wordsbtl/student/submit')!==-1;}"
                + "function rewriteSubmitFormBody(body){if(!activeCfg.disguiseEnabled||typeof body!=='string'||body.indexOf('submitJson')===-1)return body;"
                + "try{var pairs=body.split('&'),idx=-1,rawVal='';"
                + "for(var i=0;i<pairs.length;i++){var eq=pairs[i].indexOf('=');"
                + "var k=eq>=0?decodeURIComponent(pairs[i].slice(0,eq).replace(/\\+/g,' ')):pairs[i];"
                + "if(k==='submitJson'){idx=i;rawVal=eq>=0?pairs[i].slice(eq+1):'';break;}}"
                + "if(idx<0||!rawVal)return body;"
                + "var dec=decodeURIComponent(rawVal.replace(/\\+/g,' ')),dbl=false,sj=null;"
                + "try{sj=JSON.parse(dec);}catch(e1){sj=JSON.parse(decodeURIComponent(dec));dbl=true;}"
                + "var n=Array.isArray(sj.wordInfos)?sj.wordInfos.length:0;"
                + "var sec=activeCfg.disguiseSeconds>0?activeCfg.disguiseSeconds:(n>0?Math.max(10,Math.round(n*(2.5+Math.random()*1.5))):30);"
                + "var ms=sec*1000,changed=false;"
                + "if(typeof sj.duration==='number'){sj.duration=ms;changed=true;}"
                + "if(n>0){var base=now()-ms,gap=n>1?ms/(n-1):0,prev=-Infinity;"
                + "for(var j=0;j<n;j++){var wi=sj.wordInfos[j];if(!wi||typeof wi!=='object'||wi.answerTime===undefined)continue;"
                + "var t=Math.round(base+gap*j);if(gap>40)t+=Math.floor((Math.random()-0.5)*Math.min(gap*0.3,200));"
                + "if(t<=prev)t=prev+1;prev=t;wi.answerTime=t;changed=true;}}"
                + "if(!changed)return body;"
                + "var outStr=JSON.stringify(sj);var enc=encodeURIComponent(dbl?encodeURIComponent(outStr):outStr);"
                + "pairs[idx]='submitJson='+enc;state.submitRewrites++;return pairs.join('&');}catch(e){return body;}}"
                + "function installSubmitHook(){if(window.__up366_pk_net_hook)return;window.__up366_pk_net_hook=true;"
                + "try{if(typeof window.fetch==='function'){var origFetch=window.fetch;"
                + "window.fetch=function(input,init){try{var url=typeof input==='string'?input:(input&&input.url)||'';"
                + "if(isPkSubmitUrl(url)&&init&&typeof init.body==='string'){"
                + "var nb=rewriteSubmitFormBody(init.body);"
                + "if(nb!==init.body){var copy={};for(var k in init)copy[k]=init[k];copy.body=nb;init=copy;}}"
                + "}catch(e){}return origFetch.call(this,input,init);};}}catch(e){}"
                + "try{if(window.XMLHttpRequest&&XMLHttpRequest.prototype){var origOpen=XMLHttpRequest.prototype.open;"
                + "var origSend=XMLHttpRequest.prototype.send;"
                + "XMLHttpRequest.prototype.open=function(m,u){this.__u366PkUrl=u;return origOpen.apply(this,arguments);};"
                + "XMLHttpRequest.prototype.send=function(body){try{if(isPkSubmitUrl(this.__u366PkUrl)&&typeof body==='string'){"
                + "body=rewriteSubmitFormBody(body);}}catch(e){}return origSend.call(this,body);};}}catch(e){}}"

                + "function tick(){if(!state.running)return;"
                + "var choiceRoot=findVisible('.u3-pk-core');"
                + "if(choiceRoot){tickChoice(choiceRoot);return;}"
                + "var spellRoot=findVisible('.u3-spell');"
                + "if(spellRoot){tickSpell(spellRoot);return;}"
                + "state.mode='waiting';}"

                + "function restartTimer(){if(state.timer){clearInterval(state.timer);state.timer=null;}"
                + "if(state.running)state.timer=setInterval(tick,activeCfg.skipAnim?TICK_FAST_MS:TICK_MS);}"

                + "function snapshot(){return {installed:true,running:state.running,mode:state.mode,"
                + "answered:state.answered,correct:state.correct,wrong:state.wrong,failed:state.failed,"
                + "lastAction:state.lastAction,lastError:state.lastError,skipAnim:activeCfg.skipAnim,"
                + "accuracy:activeCfg.accuracy,intervalMs:activeCfg.intervalMs,submitRewrites:state.submitRewrites};}"

                + "var api={state:state,start:function(nextCfg){activeCfg=nextCfg||activeCfg;"
                + "restoreAutomationHooks();"
                + "installSubmitHook();applySkipStyle(!!activeCfg.skipAnim);"
                + "if(!state.running){state.running=true;state.mode='waiting';state.lastKey='';"
                + "state.pendingKey='';state.blockedKey='';state.awaitKey='';state.speedAt=0;state.warnedKey='';"
                + "state.spellLastKey='';state.spellPendingKey='';state.spellAwaitAt=0;state.spellSpeedAt=0;"
                + "state.fallbackWordKey='';state.fallbackSeq=null;state.lastError='';}"
                + "restartTimer();tick();return snapshot();},"
                + "update:function(nextCfg){activeCfg=nextCfg||activeCfg;"
                + "if(state.running){applySkipStyle(!!activeCfg.skipAnim);restartTimer();}return snapshot();},"
                + "stop:function(){state.running=false;state.awaitKey='';state.speedAt=0;"
                + "state.spellAwaitAt=0;state.spellSpeedAt=0;state.fallbackSeq=null;"
                + "applySkipStyle(false);restartTimer();return snapshot();},"
                + "status:snapshot};"
                + "window[KEY]=api;return JSON.stringify(api.start(cfg));"
                + "}catch(e){return JSON.stringify({error:String(e&&e.message||e)});}})()";
    }

    /** Updates options on an already-installed controller without restarting counters. */
    static String updateScript(Options options) {
        Options safe = options == null ? new Options(true, 100, 50, true, 0) : options;
        return "(function(){try{var c=window." + CONTROLLER_KEY + ";"
                + "if(!c||typeof c.update!=='function')return JSON.stringify({installed:false,running:false});"
                + "return JSON.stringify(c.update(" + safe.toJsObject() + "));"
                + "}catch(e){return JSON.stringify({error:String(e&&e.message||e)});}})()";
    }

    /** Reads live stats from the in-page Word PK controller. */
    static String statusScript() {
        return "(function(){try{var c=window." + CONTROLLER_KEY + ";"
                + "if(!c||typeof c.status!=='function')return JSON.stringify({installed:false,running:false});"
                + "return JSON.stringify(c.status());"
                + "}catch(e){return JSON.stringify({error:String(e&&e.message||e)});}})()";
    }

    /** Stops the in-page Word PK controller, removes injected CSS and returns final stats. */
    static String stopScript() {
        return "(function(){try{var c=window." + CONTROLLER_KEY + ";"
                + "if(!c||typeof c.stop!=='function'){"
                + "var ex=document.getElementById('" + SKIP_STYLE_ID + "');"
                + "if(ex&&ex.parentNode)ex.parentNode.removeChild(ex);"
                + "return JSON.stringify({installed:false,running:false});}"
                + "return JSON.stringify(c.stop());"
                + "}catch(e){return JSON.stringify({error:String(e&&e.message||e)});}})()";
    }
}
