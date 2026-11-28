package io.github.adkimsm.up366.hook;

import org.json.JSONObject;

import java.util.Map;

/** Uses the common-answer page's existing component events; never calls the native bridge. */
final class CommonAnswerScripts {
    private CommonAnswerScripts() {}

    static String fill(Map<String, String> answers) {
        return "(function(){try{var answers=" + new JSONObject(answers) + ";"
                + "var out={adapter:'common_answer',filled:0,verified:0,clickedOptions:0,"
                + "updated:0,missing:0,noOption:0,blocked:0,failed:0};"
                + "var root=document.querySelector('#app');"
                + "if(!root||!root._vnode)return JSON.stringify({error:'unsupported_common_answer_page'});"
                + "var seen=new Set(),components=[],nodes=0;"
                + "function walk(v){if(!v||typeof v!=='object'||seen.has(v)||nodes++>20000)return;"
                + "seen.add(v);if(v.component){var c=v.component;components.push(c);walk(c.subTree);}"
                + "if(Array.isArray(v.children))v.children.forEach(walk);"
                + "if(v.suspense){walk(v.suspense.activeBranch);}}walk(root._vnode);"
                + "function questions(p){var map=Object.create(null);"
                + "function add(q){if(!q||typeof q!=='object')return;"
                + "if(q.question_id)map[String(q.question_id)]=q;"
                + "if(Array.isArray(q.questions_list))q.questions_list.forEach(add);}"
                + "if(p.questionMap){if(typeof p.questionMap.forEach==='function')p.questionMap.forEach(add);"
                + "else Object.keys(p.questionMap).forEach(function(k){add(p.questionMap[k]);});}"
                + "function section(s){if(!s||typeof s!=='object')return;add(s);add(s.content);"
                + "if(Array.isArray(s.sliders))s.sliders.forEach(section);"
                + "if(Array.isArray(s.elementList))s.elementList.forEach(section);}"
                + "if(Array.isArray(p.sections))p.sections.forEach(section);"
                + "if(Array.isArray(p.elementList))p.elementList.forEach(section);return map;}"
                + "var host=null,best=0,qmap=null;"
                + "components.forEach(function(c){var p=c.props||{},vp=c.vnode&&c.vnode.props||{};"
                + "if(!p.userStatusRecord||typeof vp.onUpdateUserStatus!=='function'||typeof c.emit!=='function')return;"
                + "var m=questions(p),count=Object.keys(answers).filter(function(k){return !!m[k]&&!!p.userStatusRecord[k];}).length;"
                + "if(count>best){host=c;qmap=m;best=count;}});"
                + "if(!host)return JSON.stringify({error:'common_answer_state_unavailable'});"
                + "if(host.props.isSubmit)return JSON.stringify({error:'paper_already_submitted'});"
                + "Object.keys(answers).forEach(function(qid){var q=qmap[qid],state=host.props.userStatusRecord[qid];"
                + "if(!q||!state){out.missing++;return;}"
                + "if(Number(q.question_type)!==1){out.blocked++;return;}"
                + "var answer=String(answers[qid]);"
                + "if(!Array.isArray(q.options)||!q.options.some(function(o){return String(o.id)===answer;})){out.noOption++;return;}"
                + "if(String(state.answers)===answer){out.filled++;out.verified++;return;}"
                + "var single=components.find(function(c){return c.type&&c.type.__name==='SingleChoice'"
                + "&&c.props&&c.props.questionObj&&String(c.props.questionObj.question_id)===qid;});"
                + "var option=null;if(single)option=components.find(function(c){"
                + "if(!c.type||c.type.__name!=='ChoiceOption'||!c.vnode||String(c.vnode.key)!==answer)return false;"
                + "for(var p=c.parent;p;p=p.parent){if(p===single)return true;}return false;});"
                + "if(option&&option.props.disable){out.blocked++;return;}"
                + "if(option){var el=option.vnode.el,content=el&&el.querySelector('.content');"
                + "if(!content){out.failed++;return;}content.click();out.clickedOptions++;}"
                + "else{var next=Object.assign({},state,{answers:answer});"
                + "host.emit('update-user-status',next,qid);out.updated++;}"
                + "if(String(host.props.userStatusRecord[qid].answers)===answer){out.filled++;out.verified++;}"
                + "else out.failed++;});return JSON.stringify(out);"
                + "}catch(e){return JSON.stringify({error:'common_answer_fill_failed'});}})()";
    }
}
