package io.github.adkimsm.up366.hook;

/**
 * Self-contained ES5 page scripts for the standalone AutoBoat (百舸争流 / Cocos Creator 3.8
 * {@code regatta.up366.cn}) automation. Kept free of Android types so the generated JavaScript can
 * be unit-tested in Java and executed directly in Node/JSDOM.
 *
 * <p>Supports BOTH Cocos {@code AnswerArea} protocols:
 * <ul>
 *   <li><b>v2 (current live server-graded protocol)</b>: {@code aa._question}
 *       ({@code questionId}, {@code questionText}, {@code optionList}), {@code aa._selectedIndex},
 *       {@code aa.nextBtn.interactable}, and {@code WrongWordCard}. Answers are resolved offline
 *       via {@link RegattaDictionary} (pushed by {@link AutoBoat} via {@link #provideAnswerScript})
 *       and an in-page learned cache.</li>
 *   <li><b>v1 (legacy client-graded protocol)</b>: {@code aa._answerIndex}, {@code aa._answered},
 *       and {@code aa._wordId}.</li>
 * </ul>
 */
final class AutoBoatScripts {
    static final String CONTROLLER_KEY = "__up366_auto_boat";

    static final class Options {
        final boolean skipAnim;
        final int accuracy;
        final int answerDelayMs;
        final int nextDelayMs;

        Options(boolean skipAnim, int accuracy, int answerDelayMs, int nextDelayMs) {
            this.skipAnim = skipAnim;
            this.accuracy = Math.max(0, Math.min(100, accuracy));
            this.answerDelayMs = Math.max(0, Math.min(60_000, answerDelayMs));
            this.nextDelayMs = Math.max(0, Math.min(60_000, nextDelayMs));
        }

        String toJsObject() {
            return "{skipAnim:" + skipAnim
                    + ",accuracy:" + accuracy
                    + ",answerDelayMs:" + answerDelayMs
                    + ",nextDelayMs:" + nextDelayMs + "}";
        }
    }

    private AutoBoatScripts() {}

    /** Read-only probe to locate the Cocos Creator 3.8 AutoBoat WebView. */
    static String probeScript() {
        return "(function(){try{"
                + "var cc=window.cc||(typeof globalThis!=='undefined'?globalThis.cc:null);"
                + "var dir=cc&&(cc.director||(cc.Director&&cc.Director.instance));"
                + "var hasCc=!!(cc&&dir&&typeof dir.getScene==='function');"
                + "var scene=hasCc?dir.getScene():null;"
                + "var hasArea=false,protocol='';"
                + "function collectComps(root){var out=[];if(!root)return out;"
                + "if(cc.Component&&typeof root.getComponentsInChildren==='function'){"
                + "try{var g=root.getComponentsInChildren(cc.Component);if(g&&g.length)return g;}catch(e){}}"
                + "var stack=[root],seen=0;"
                + "while(stack.length&&seen<2000){var n=stack.pop();seen++;if(!n)continue;"
                + "var cs=n._components||n.components;"
                + "if(cs&&cs.length){for(var i=0;i<cs.length;i++)out.push(cs[i]);}"
                + "var ch=n._children||n.children;"
                + "if(ch&&ch.length){for(var j=0;j<ch.length;j++)stack.push(ch[j]);}}"
                + "return out;}"
                + "if(scene){var cs=collectComps(scene);"
                + "for(var i=0;i<cs.length;i++){var x=cs[i];"
                + "if(!x||!Array.isArray(x.options)||typeof x.onSelect!=='function')continue;"
                + "if(x._answerIndex!==undefined){hasArea=true;protocol='v1';break;}"
                + "if('_question' in x){hasArea=true;protocol='v2';break;}}}"
                + "var c=window." + CONTROLLER_KEY + ";"
                + "var href='';try{href=location.href;}catch(e){}"
                + "var b=0;try{b=Math.min((document.body&&document.body.textContent"
                + "?document.body.textContent.length:0),20000);}catch(e){}"
                + "return JSON.stringify({href:href,hasCc:hasCc,hasScene:!!scene,"
                + "hasArea:hasArea,protocol:protocol,"
                + "hasCanvas:!!document.getElementById('GameCanvas'),bodyLen:b,"
                + "running:!!(c&&c.state&&c.state.running),"
                + "answered:(c&&c.state&&c.state.answered)||0});"
                + "}catch(e){return JSON.stringify({error:String(e&&e.message||e)});}})()";
    }

    /** Installs (idempotently) and starts the in-page AutoBoat controller with {@code options}. */
    static String startScript(Options options) {
        Options safe = options == null ? new Options(true, 100, 0, 0) : options;
        return "(function(){try{"
                + "var cfg=" + safe.toJsObject() + ";"
                + "var KEY='" + CONTROLLER_KEY + "';"
                + "if(window[KEY]&&typeof window[KEY].start==='function'){"
                + "return JSON.stringify(window[KEY].start(cfg));}"

                + "var TICK_MS=100,TICK_FAST_MS=40,FAST_ANIM_DURATION=0.01,"
                + "NEXT_RETRY_MS=2500,NEXT_RETRY_FAST_MS=400,NEXT_MAX_TRIES=4,"
                + "LOOKUP_TIMEOUT_MS=4000;"
                + "var hasOwn=Object.prototype.hasOwnProperty;"
                + "var state={running:false,inArea:false,protocol:'',dictSource:'',dictScore:0,"
                + "dictSecondScore:0,timer:null,answered:0,correct:0,wrong:0,skipped:0,"
                + "lastAction:'',lastError:'',lastKey:'',pendingKey:'',pendingAt:0,"
                + "answeredAt:0,nextKey:'',nextTries:0,nextLastAt:0,"
                + "pendingLookup:null,lookupStartedAt:0,lastLearned:null,lastWrong:null,"
                + "awaitingVerdict:null};"
                + "var activeCfg=cfg;"
                + "var cachedArea=null;"
                + "var cachedWrongCard=null;"
                + "var resolvedMap={};"
                + "var learnedMap={};"

                + "function now(){return Date.now();}"
                + "function getCc(){return window.cc||(typeof globalThis!=='undefined'?globalThis.cc:null);}"
                + "function getScene(){var cc=getCc();"
                + "var dir=cc&&(cc.director||(cc.Director&&cc.Director.instance));"
                + "return (dir&&typeof dir.getScene==='function')?dir.getScene():null;}"
                + "function collectComps(root){var cc=getCc(),out=[];if(!root)return out;"
                + "if(cc&&cc.Component&&typeof root.getComponentsInChildren==='function'){"
                + "try{var g=root.getComponentsInChildren(cc.Component);if(g&&g.length)return g;}catch(e){}}"
                + "var stack=[root],seen=0;"
                + "while(stack.length&&seen<2000){var n=stack.pop();seen++;if(!n)continue;"
                + "var cs=n._components||n.components;"
                + "if(cs&&cs.length){for(var i=0;i<cs.length;i++)out.push(cs[i]);}"
                + "var ch=n._children||n.children;"
                + "if(ch&&ch.length){for(var j=0;j<ch.length;j++)stack.push(ch[j]);}}"
                + "return out;}"

                + "function areaProtocol(aa){if(!aa||aa.isValid===false||!aa.node||!aa.node.isValid)return '';"
                + "if(!Array.isArray(aa.options)||typeof aa.onSelect!=='function')return '';"
                + "if(aa._answerIndex!==undefined)return 'v1';"
                + "if('_question' in aa)return 'v2';"
                + "return '';}"
                + "function isAreaValid(aa){return !!areaProtocol(aa);}"

                + "function findAnswerArea(){if(isAreaValid(cachedArea))return cachedArea;"
                + "cachedArea=null;"
                + "var scene=getScene();if(!scene)return null;"
                + "var cs=collectComps(scene);"
                + "for(var i=0;i<cs.length;i++){var c=cs[i];if(isAreaValid(c)){cachedArea=c;return c;}}"
                + "return null;}"

                + "function isWrongCardValid(ww){return !!(ww&&ww.isValid!==false&&ww.node&&ww.node.isValid"
                + "&&typeof ww._onNextClick==='function'&&('_wordMeaning' in ww));}"
                + "function findWrongWordCard(){if(isWrongCardValid(cachedWrongCard))return cachedWrongCard;"
                + "cachedWrongCard=null;"
                + "var scene=getScene();if(!scene)return null;"
                + "var cs=collectComps(scene);"
                + "for(var i=0;i<cs.length;i++){var c=cs[i];if(isWrongCardValid(c)){cachedWrongCard=c;return c;}}"
                + "return null;}"

                + "function applySkipDurations(aa,on){if(!aa)return;"
                + "var opts=Array.isArray(aa.options)?aa.options:[],i,opt;"
                + "if(on){"
                + "if(!hasOwn.call(aa,'__u366_bg'))aa.__u366_bg=aa.bgTweenDuration;"
                + "aa.bgTweenDuration=0;"
                + "if(!hasOwn.call(aa,'__u366_next'))aa.__u366_next=aa.nextClickAnimDuration;"
                + "aa.nextClickAnimDuration=FAST_ANIM_DURATION;"
                + "for(i=0;i<opts.length;i++){opt=opts[i];if(!opt)continue;"
                + "if(!hasOwn.call(opt,'__u366_click'))opt.__u366_click=opt.clickAnimDuration;"
                + "opt.clickAnimDuration=FAST_ANIM_DURATION;}"
                + "}else{"
                + "if(hasOwn.call(aa,'__u366_bg')){aa.bgTweenDuration=aa.__u366_bg;delete aa.__u366_bg;}"
                + "if(hasOwn.call(aa,'__u366_next')){aa.nextClickAnimDuration=aa.__u366_next;delete aa.__u366_next;}"
                + "for(i=0;i<opts.length;i++){opt=opts[i];if(!opt)continue;"
                + "if(hasOwn.call(opt,'__u366_click')){opt.clickAnimDuration=opt.__u366_click;delete opt.__u366_click;}}"
                + "}}"

                + "function clickEventType(cc){"
                + "return (cc&&cc.Button&&cc.Button.EventType&&cc.Button.EventType.CLICK)"
                + "||(cc&&cc.EventType&&cc.EventType.CLICK)||'click';}"
                + "function isOptionValid(opt){if(!opt||opt.isValid===false)return false;"
                + "if(opt.node&&(opt.node.isValid===false||opt.node.active===false))return false;"
                + "return true;}"
                + "function normWord(s){return String(s||'').trim().replace(/\\s+/g,' ').toLowerCase();}"
                + "function splitCnTokens(s){"
                + "var cleaned=String(s||'').replace(/[（(][^）)]*[）)]|\\[[^\\]]*\\]|【[^】]*】/g,' ');"
                + "var raw=cleaned.split(/[，,；;、。！？\\/\\s|·~～：:《》“”\"'a-zA-Z0-9.\\-…]+/);"
                + "var out=[];for(var i=0;i<raw.length;i++){var t=raw[i].trim();"
                + "if(t&&/[\\u4e00-\\u9fff]/.test(t))out.push(t);}return out;}"
                + "function matchLearned(word,optionTexts){var m=learnedMap[normWord(word)];if(!m)return -1;"
                + "var mToks=splitCnTokens(m);if(!mToks.length)return -1;"
                + "var bestIdx=-1,bestScore=0,second=0;"
                + "for(var i=0;i<optionTexts.length;i++){var oToks=splitCnTokens(optionTexts[i]);"
                + "var sc=0;for(var a=0;a<oToks.length;a++){var ot=oToks[a];"
                + "for(var b=0;b<mToks.length;b++){var mt=mToks[b];"
                + "if(ot===mt)sc=Math.max(sc,1000+ot.length*20);"
                + "else if(ot.length>=2&&mt.indexOf(ot)>=0)sc=Math.max(sc,600+ot.length*10);"
                + "else if(mt.length>=2&&ot.indexOf(mt)>=0)sc=Math.max(sc,500+mt.length*10);}}"
                + "if(sc>bestScore){second=bestScore;bestScore=sc;bestIdx=i;}else if(sc>second){second=sc;}}"
                + "return (bestIdx>=0&&bestScore>second)?bestIdx:-1;}"
                + "function recordLearned(word,meaning){var k=normWord(word),m=String(meaning||'').trim();"
                + "if(!k||!m)return;"
                + "if(!learnedMap[k])learnedMap[k]=m;"
                + "else if(learnedMap[k].indexOf(m)<0)learnedMap[k]+='；'+m;"
                + "state.lastLearned={word:String(word||'').trim(),meaning:m};}"
                + "function pickWrongIndex(opts,correctIdx,count){var pool=[];"
                + "var lim=Math.min(opts.length,count);for(var i=0;i<lim;i++){"
                + "if(i!==correctIdx&&isOptionValid(opts[i]))pool.push(i);}"
                + "return pool.length>0?pool[Math.floor(Math.random()*pool.length)]:correctIdx;}"

                + "function tickV1(aa){"
                + "var key=[aa._wordId,aa._answerIndex,aa._questionStartMs].join('|');"
                + "if(!aa._answered){"
                + "if(typeof aa._answerIndex!=='number'||aa._answerIndex<0)return;"
                + "if(key===state.lastKey)return;"
                + "if(state.pendingKey!==key){state.pendingKey=key;state.pendingAt=now();}"
                + "if(now()-state.pendingAt<activeCfg.answerDelayMs)return;"
                + "if(typeof aa.canAnswer==='function'&&!aa.canAnswer()){state.lastError='cannot_answer';return;}"
                + "state.pendingKey='';state.lastError='';"
                + "var answerIndex=aa._answerIndex,opts=aa.options;"
                + "var wantCorrect=Math.random()*100<activeCfg.accuracy;"
                + "var chosen=wantCorrect?answerIndex:pickWrongIndex(opts,answerIndex,opts.length);"
                + "var opt=opts[chosen];"
                + "if(!opt){state.skipped++;state.lastKey=key;state.lastAction='skip_no_option';"
                + "state.lastError='option_missing';return;}"
                + "var evType=clickEventType(getCc());"
                + "if(opt.node&&typeof opt.node.emit==='function'){try{opt.node.emit(evType,opt.node);}catch(e){}}"
                + "if(!aa._answered&&typeof aa.onSelect==='function'){try{aa.onSelect(chosen);}catch(e){"
                + "state.lastError=String(e&&e.message||e);}}"
                + "state.lastKey=key;state.answered++;state.dictSource='v1_native';"
                + "state.dictScore=2000;state.dictSecondScore=0;"
                + "if(chosen===answerIndex){state.correct++;state.lastAction='answer_correct';}"
                + "else{state.wrong++;state.lastAction='answer_wrong';}"
                + "state.answeredAt=now();state.nextKey=key;state.nextTries=0;state.nextLastAt=0;"
                + "return;}"
                + "if(state.nextKey!==key){state.nextKey=key;state.nextTries=0;state.nextLastAt=0;"
                + "if(state.lastKey!==key||!state.answeredAt)state.answeredAt=now();}"
                + "if(state.nextTries>=NEXT_MAX_TRIES)return;"
                + "var t=now();"
                + "if(t-state.answeredAt<activeCfg.nextDelayMs)return;"
                + "var retryMs=activeCfg.skipAnim?NEXT_RETRY_FAST_MS:NEXT_RETRY_MS;"
                + "if(state.nextTries>0&&t-state.nextLastAt<retryMs)return;"
                + "if(typeof aa.onNext==='function'){state.nextTries++;state.nextLastAt=t;state.lastAction='next';"
                + "try{aa.onNext();}catch(e){state.lastError=String(e&&e.message||e);}}}"

                + "function tickV2(aa){"
                + "var q=aa._question;"
                + "if(!q||!Array.isArray(q.optionList)||q.optionList.length===0){state.pendingLookup=null;return;}"
                + "var qid=String(q.questionId||'')+'|'+String(aa._questionStartMs||0);"
                + "var optionTexts=[];for(var i=0;i<q.optionList.length;i++){"
                + "optionTexts.push(String(q.optionList[i]&&q.optionList[i].text||''));}"

                + "if(aa._selectedIndex===null||aa._selectedIndex===undefined){"
                + "if(qid===state.lastKey)return;"
                + "if(state.pendingKey!==qid){state.pendingKey=qid;state.pendingAt=now();state.lookupStartedAt=0;}"
                + "var res=resolvedMap[qid];"
                + "if(!res){var learnedIdx=matchLearned(q.questionText,optionTexts);"
                + "if(learnedIdx>=0){res={index:learnedIdx,source:'learned',score:1000,secondScore:0};resolvedMap[qid]=res;}}"
                + "if(!res){"
                + "if(!state.pendingLookup||state.pendingLookup.qid!==qid){"
                + "state.pendingLookup={qid:qid,questionId:String(q.questionId||''),"
                + "questionText:String(q.questionText||''),options:optionTexts};"
                + "state.lookupStartedAt=now();}"
                + "if(now()-state.lookupStartedAt<LOOKUP_TIMEOUT_MS)return;"
                + "res={index:-1,source:'timeout',score:0,secondScore:0};resolvedMap[qid]=res;state.pendingLookup=null;}"
                + "if(now()-state.pendingAt<activeCfg.answerDelayMs)return;"
                + "if(typeof aa.canAnswer==='function'&&!aa.canAnswer()){state.lastError='cannot_answer';return;}"
                + "state.pendingKey='';state.pendingLookup=null;state.lastError='';"
                + "var opts=aa.options,optCount=Math.min(opts.length,q.optionList.length);"
                + "var matchIndex=typeof res.index==='number'?res.index:-1;"
                + "var chosen=0,intentionalWrong=false;"
                + "if(matchIndex>=0&&matchIndex<optCount){"
                + "var wantCorrect=Math.random()*100<activeCfg.accuracy;"
                + "if(wantCorrect){chosen=matchIndex;}else{chosen=pickWrongIndex(opts,matchIndex,optCount);intentionalWrong=(chosen!==matchIndex);}"
                + "}else{for(var k=0;k<optCount;k++){if(isOptionValid(opts[k])){chosen=k;break;}}}"
                + "var opt=opts[chosen];"
                + "if(!opt){state.skipped++;state.lastKey=qid;state.lastAction='skip_no_option';"
                + "state.lastError='option_missing';return;}"
                + "var evType=clickEventType(getCc());"
                + "if(opt.node&&typeof opt.node.emit==='function'){try{opt.node.emit(evType,opt.node);}catch(e){}}"
                + "if((aa._selectedIndex===null||aa._selectedIndex===undefined)&&typeof aa.onSelect==='function'){"
                + "try{aa.onSelect(chosen);}catch(e){state.lastError=String(e&&e.message||e);}}"
                + "state.lastKey=qid;state.answered++;state.dictSource=res.source||'';"
                + "state.dictScore=typeof res.score==='number'?res.score:0;"
                + "state.dictSecondScore=typeof res.secondScore==='number'?res.secondScore:0;"
                + "state.lastAction='submitted';"
                + "state.awaitingVerdict={qid:qid,text:String(q.questionText||''),"
                + "options:optionTexts,chosenText:optionTexts[chosen]||'',"
                + "source:state.dictSource,score:state.dictScore,secondScore:state.dictSecondScore,"
                + "intentionalWrong:intentionalWrong,counted:false};"
                + "state.answeredAt=now();state.nextKey=qid;state.nextTries=0;state.nextLastAt=0;"
                + "return;}"

                + "var ww=findWrongWordCard();"
                + "if(ww&&ww.node&&ww.node.active){"
                + "if(state.awaitingVerdict&&!state.awaitingVerdict.counted){"
                + "state.wrong++;state.awaitingVerdict.counted=true;"
                + "state.lastAction='answer_wrong';state.answeredAt=now();"
                + "state.nextTries=0;state.nextLastAt=0;"
                + "if(ww._wordText&&ww._wordMeaning)recordLearned(ww._wordText,ww._wordMeaning);"
                + "state.lastWrong={protocol:state.protocol,source:state.awaitingVerdict.source||'',"
                + "score:state.awaitingVerdict.score||0,secondScore:state.awaitingVerdict.secondScore||0,"
                + "intentional:!!state.awaitingVerdict.intentionalWrong,"
                + "word:state.awaitingVerdict.text||'',chosen:state.awaitingVerdict.chosenText||'',"
                + "options:state.awaitingVerdict.options||[],meaning:String(ww._wordMeaning||'')};}"
                + "var tW=now();if(tW-state.answeredAt<activeCfg.nextDelayMs)return;"
                + "if(activeCfg.skipAnim){"
                + "if(typeof ww._stopCountdown==='function'){try{ww._stopCountdown();}catch(e){}}"
                + "ww._remain=0;"
                + "if(typeof ww._setNextEnabled==='function'){try{ww._setNextEnabled(true);}catch(e){}}"
                + "else if(ww.nextBtn){ww.nextBtn.interactable=true;}}"
                + "if(ww.nextBtn&&ww.nextBtn.interactable){"
                + "var retryW=activeCfg.skipAnim?NEXT_RETRY_FAST_MS:NEXT_RETRY_MS;"
                + "if(state.nextTries>=NEXT_MAX_TRIES)return;"
                + "if(state.nextTries>0&&tW-state.nextLastAt<retryW)return;"
                + "state.nextTries++;state.nextLastAt=tW;state.lastAction='wrong_next';"
                + "try{ww._onNextClick();}catch(e){state.lastError=String(e&&e.message||e);}}"
                + "return;}"

                + "if(aa.nextBtn&&aa.nextBtn.interactable){"
                + "if(state.awaitingVerdict&&!state.awaitingVerdict.counted){"
                + "state.correct++;state.awaitingVerdict.counted=true;"
                + "state.lastAction='answer_correct';state.answeredAt=now();"
                + "recordLearned(state.awaitingVerdict.text,state.awaitingVerdict.chosenText);}"
                + "if(state.nextKey!==qid){state.nextKey=qid;state.nextTries=0;state.nextLastAt=0;}"
                + "if(state.nextTries>=NEXT_MAX_TRIES)return;"
                + "var tN=now();if(tN-state.answeredAt<activeCfg.nextDelayMs)return;"
                + "var retryN=activeCfg.skipAnim?NEXT_RETRY_FAST_MS:NEXT_RETRY_MS;"
                + "if(state.nextTries>0&&tN-state.nextLastAt<retryN)return;"
                + "if(typeof aa.onNext==='function'){state.nextTries++;state.nextLastAt=tN;state.lastAction='next';"
                + "try{aa.onNext();}catch(e){state.lastError=String(e&&e.message||e);}}}}"

                + "function tick(){if(!state.running)return;"
                + "var aa=findAnswerArea();"
                + "if(!aa){state.inArea=false;state.pendingLookup=null;return;}"
                + "var proto=areaProtocol(aa);"
                + "state.inArea=true;state.protocol=proto;"
                + "applySkipDurations(aa,!!activeCfg.skipAnim);"
                + "if(proto==='v1')tickV1(aa);else if(proto==='v2')tickV2(aa);}"

                + "function restartTimer(){if(state.timer){clearInterval(state.timer);state.timer=null;}"
                + "if(state.running)state.timer=setInterval(tick,activeCfg.skipAnim?TICK_FAST_MS:TICK_MS);}"

                + "function snapshot(){var learned=state.lastLearned;state.lastLearned=null;"
                + "var wrong=state.lastWrong;state.lastWrong=null;"
                + "return {installed:true,running:state.running,inArea:state.inArea,"
                + "protocol:state.protocol,dictSource:state.dictSource,"
                + "answered:state.answered,correct:state.correct,wrong:state.wrong,skipped:state.skipped,"
                + "lastAction:state.lastAction,lastError:state.lastError,skipAnim:activeCfg.skipAnim,"
                + "accuracy:activeCfg.accuracy,answerDelayMs:activeCfg.answerDelayMs,"
                + "nextDelayMs:activeCfg.nextDelayMs,pendingLookup:state.pendingLookup,"
                + "lastLearned:learned,lastWrong:wrong};}"

                + "var api={state:state,start:function(nextCfg){activeCfg=nextCfg||activeCfg;"
                + "if(!state.running){state.running=true;state.inArea=false;state.protocol='';"
                + "state.dictSource='';state.dictScore=0;state.dictSecondScore=0;"
                + "state.answered=0;state.correct=0;state.wrong=0;state.skipped=0;"
                + "state.lastKey='';state.pendingKey='';state.pendingAt=0;"
                + "state.answeredAt=0;state.nextKey='';state.nextTries=0;state.nextLastAt=0;"
                + "state.pendingLookup=null;state.lookupStartedAt=0;state.lastLearned=null;"
                + "state.lastWrong=null;state.awaitingVerdict=null;state.lastAction='';state.lastError='';"
                + "resolvedMap={};}"
                + "restartTimer();tick();return snapshot();},"
                + "provideAnswer:function(qid,matchIndex,source,score,secondScore){if(qid){"
                + "resolvedMap[qid]={index:typeof matchIndex==='number'?matchIndex:-1,"
                + "source:String(source||''),score:typeof score==='number'?score:0,"
                + "secondScore:typeof secondScore==='number'?secondScore:0};"
                + "if(state.pendingLookup&&state.pendingLookup.qid===qid)state.pendingLookup=null;}"
                + "if(state.running)tick();return snapshot();},"
                + "update:function(nextCfg){activeCfg=nextCfg||activeCfg;"
                + "if(state.running){var aa=cachedArea||findAnswerArea();"
                + "if(aa)applySkipDurations(aa,!!activeCfg.skipAnim);restartTimer();}return snapshot();},"
                + "stop:function(){state.running=false;state.inArea=false;state.pendingLookup=null;"
                + "var aa=cachedArea||findAnswerArea();if(aa)applySkipDurations(aa,false);"
                + "cachedArea=null;cachedWrongCard=null;restartTimer();return snapshot();},"
                + "status:snapshot};"
                + "window[KEY]=api;return JSON.stringify(api.start(cfg));"
                + "}catch(e){return JSON.stringify({error:String(e&&e.message||e)});}})()";
    }

    /** Pushes an offline dictionary resolution for {@code qid} back into the page controller. */
    static String provideAnswerScript(String qid, int matchIndex, String source) {
        return provideAnswerScript(qid, matchIndex, source, 0, 0);
    }

    /** Pushes an offline dictionary resolution with score diagnostics back into the page controller. */
    static String provideAnswerScript(String qid, int matchIndex, String source,
                                      int score, int secondScore) {
        return "(function(){try{var c=window." + CONTROLLER_KEY + ";"
                + "if(!c||typeof c.provideAnswer!=='function')"
                + "return JSON.stringify({installed:false,running:false});"
                + "return JSON.stringify(c.provideAnswer("
                + jsQuote(qid) + ","
                + matchIndex + ","
                + jsQuote(source) + ","
                + score + ","
                + secondScore + "));"
                + "}catch(e){return JSON.stringify({error:String(e&&e.message||e)});}})()";
    }

    private static String jsQuote(String value) {
        if (value == null) return "\"\"";
        StringBuilder sb = new StringBuilder(value.length() + 2);
        sb.append('"');
        for (int i = 0; i < value.length(); i++) {
            char ch = value.charAt(i);
            switch (ch) {
                case '\\': sb.append("\\\\"); break;
                case '"': sb.append("\\\""); break;
                case '\n': sb.append("\\n"); break;
                case '\r': sb.append("\\r"); break;
                case '\t': sb.append("\\t"); break;
                case '\u2028': sb.append("\\u2028"); break;
                case '\u2029': sb.append("\\u2029"); break;
                default:
                    if (ch < 0x20) {
                        sb.append(String.format("\\u%04x", (int) ch));
                    } else {
                        sb.append(ch);
                    }
                    break;
            }
        }
        sb.append('"');
        return sb.toString();
    }

    /** Updates options on an already-installed controller without restarting counters. */
    static String updateScript(Options options) {
        Options safe = options == null ? new Options(true, 100, 0, 0) : options;
        return "(function(){try{var c=window." + CONTROLLER_KEY + ";"
                + "if(!c||typeof c.update!=='function')return JSON.stringify({installed:false,running:false});"
                + "return JSON.stringify(c.update(" + safe.toJsObject() + "));"
                + "}catch(e){return JSON.stringify({error:String(e&&e.message||e)});}})()";
    }

    /** Reads live stats (and any pending dictionary lookup) from the in-page AutoBoat controller. */
    static String statusScript() {
        return "(function(){try{var c=window." + CONTROLLER_KEY + ";"
                + "if(!c||typeof c.status!=='function')return JSON.stringify({installed:false,running:false});"
                + "return JSON.stringify(c.status());"
                + "}catch(e){return JSON.stringify({error:String(e&&e.message||e)});}})()";
    }

    /** Stops the in-page AutoBoat controller, restores durations and returns final stats. */
    static String stopScript() {
        return "(function(){try{var c=window." + CONTROLLER_KEY + ";"
                + "if(!c||typeof c.stop!=='function')return JSON.stringify({installed:false,running:false});"
                + "return JSON.stringify(c.stop());"
                + "}catch(e){return JSON.stringify({error:String(e&&e.message||e)});}})()";
    }
}
