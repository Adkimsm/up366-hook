package io.github.adkimsm.up366.hook;

/**
 * Self-contained ES5 page scripts for the standalone AutoBoat (百舸争流 / Cocos Creator 3.8
 * {@code regatta.up366.cn}) automation. Kept free of Android types so the generated JavaScript can
 * be unit-tested in Java and executed directly in Node/JSDOM.
 *
 * <p>Locates the Cocos {@code AnswerArea} component in the active scene, optionally compresses its
 * tween/click animation durations (restoring exact original values when disabled or stopped),
 * dispatches option click events (with {@code onSelect} fallback), and advances questions via
 * {@code onNext()}.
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
                + "var cc=window.cc;"
                + "var hasCc=!!(cc&&cc.director&&cc.Component&&typeof cc.director.getScene==='function');"
                + "var scene=hasCc?cc.director.getScene():null;"
                + "var hasArea=false;"
                + "if(scene&&typeof scene.getComponentsInChildren==='function'){"
                + "var cs=scene.getComponentsInChildren(cc.Component)||[];"
                + "for(var i=0;i<cs.length;i++){var x=cs[i];"
                + "if(x&&x._answerIndex!==undefined&&Array.isArray(x.options)&&typeof x.onSelect==='function'){"
                + "hasArea=true;break;}}}"
                + "var c=window." + CONTROLLER_KEY + ";"
                + "var href='';try{href=location.href;}catch(e){}"
                + "var b=0;try{b=Math.min((document.body&&document.body.textContent"
                + "?document.body.textContent.length:0),20000);}catch(e){}"
                + "return JSON.stringify({href:href,hasCc:hasCc,hasArea:hasArea,"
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
                + "NEXT_RETRY_MS=2500,NEXT_RETRY_FAST_MS=400,NEXT_MAX_TRIES=4;"
                + "var hasOwn=Object.prototype.hasOwnProperty;"
                + "var state={running:false,inArea:false,timer:null,answered:0,correct:0,wrong:0,skipped:0,"
                + "lastAction:'',lastError:'',lastKey:'',pendingKey:'',pendingAt:0,"
                + "answeredAt:0,nextKey:'',nextTries:0,nextLastAt:0};"
                + "var activeCfg=cfg;"
                + "var cachedArea=null;"

                + "function now(){return Date.now();}"
                + "function isAreaValid(aa){return !!(aa&&aa.isValid!==false&&aa.node&&aa.node.isValid"
                + "&&aa._answerIndex!==undefined&&Array.isArray(aa.options)&&typeof aa.onSelect==='function');}"
                + "function findAnswerArea(){if(isAreaValid(cachedArea))return cachedArea;"
                + "cachedArea=null;"
                + "var cc=window.cc;"
                + "if(!cc||!cc.director||!cc.Component||typeof cc.director.getScene!=='function')return null;"
                + "var scene=cc.director.getScene();"
                + "if(!scene||typeof scene.getComponentsInChildren!=='function')return null;"
                + "var cs=scene.getComponentsInChildren(cc.Component)||[];"
                + "for(var i=0;i<cs.length;i++){var c=cs[i];if(isAreaValid(c)){cachedArea=c;return c;}}"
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

                + "function tick(){if(!state.running)return;"
                + "var aa=findAnswerArea();"
                + "if(!aa){state.inArea=false;return;}"
                + "state.inArea=true;"
                + "applySkipDurations(aa,!!activeCfg.skipAnim);"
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
                + "var chosen=answerIndex;"
                + "if(!wantCorrect){var wrongPool=[];"
                + "for(var i=0;i<opts.length;i++){if(i!==answerIndex&&isOptionValid(opts[i]))wrongPool.push(i);}"
                + "if(wrongPool.length>0)chosen=wrongPool[Math.floor(Math.random()*wrongPool.length)];}"
                + "var opt=opts[chosen];"
                + "if(!opt){state.skipped++;state.lastKey=key;state.lastAction='skip_no_option';"
                + "state.lastError='option_missing';return;}"
                + "var evType=clickEventType(window.cc);"
                + "if(opt.node&&typeof opt.node.emit==='function'){try{opt.node.emit(evType,opt.node);}catch(e){}}"
                + "if(!aa._answered&&typeof aa.onSelect==='function'){try{aa.onSelect(chosen);}catch(e){"
                + "state.lastError=String(e&&e.message||e);}}"
                + "state.lastKey=key;state.answered++;"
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

                + "function restartTimer(){if(state.timer){clearInterval(state.timer);state.timer=null;}"
                + "if(state.running)state.timer=setInterval(tick,activeCfg.skipAnim?TICK_FAST_MS:TICK_MS);}"

                + "function snapshot(){return {installed:true,running:state.running,inArea:state.inArea,"
                + "answered:state.answered,correct:state.correct,wrong:state.wrong,skipped:state.skipped,"
                + "lastAction:state.lastAction,lastError:state.lastError,skipAnim:activeCfg.skipAnim,"
                + "accuracy:activeCfg.accuracy,answerDelayMs:activeCfg.answerDelayMs,"
                + "nextDelayMs:activeCfg.nextDelayMs};}"

                + "var api={state:state,start:function(nextCfg){activeCfg=nextCfg||activeCfg;"
                + "if(!state.running){state.running=true;state.inArea=false;"
                + "state.answered=0;state.correct=0;state.wrong=0;state.skipped=0;"
                + "state.lastKey='';state.pendingKey='';state.pendingAt=0;"
                + "state.answeredAt=0;state.nextKey='';state.nextTries=0;state.nextLastAt=0;"
                + "state.lastAction='';state.lastError='';}"
                + "restartTimer();tick();return snapshot();},"
                + "update:function(nextCfg){activeCfg=nextCfg||activeCfg;"
                + "if(state.running){var aa=cachedArea||findAnswerArea();"
                + "if(aa)applySkipDurations(aa,!!activeCfg.skipAnim);restartTimer();}return snapshot();},"
                + "stop:function(){state.running=false;state.inArea=false;"
                + "var aa=cachedArea||findAnswerArea();if(aa)applySkipDurations(aa,false);"
                + "cachedArea=null;restartTimer();return snapshot();},"
                + "status:snapshot};"
                + "window[KEY]=api;return JSON.stringify(api.start(cfg));"
                + "}catch(e){return JSON.stringify({error:String(e&&e.message||e)});}})()";
    }

    /** Updates options on an already-installed controller without restarting counters. */
    static String updateScript(Options options) {
        Options safe = options == null ? new Options(true, 100, 0, 0) : options;
        return "(function(){try{var c=window." + CONTROLLER_KEY + ";"
                + "if(!c||typeof c.update!=='function')return JSON.stringify({installed:false,running:false});"
                + "return JSON.stringify(c.update(" + safe.toJsObject() + "));"
                + "}catch(e){return JSON.stringify({error:String(e&&e.message||e)});}})()";
    }

    /** Reads live stats from the in-page AutoBoat controller. */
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
