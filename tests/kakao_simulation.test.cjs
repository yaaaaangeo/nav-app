const fs=require('fs'),vm=require('vm'),assert=require('assert');
const source=fs.readFileSync('kakao-compare.html','utf8').match(/<script>([\s\S]*)<\/script>/)[1];
const els={};function el(id){return els[id]||=( {value:({route:'test',interval:'1',rate:'1'})[id]||'',disabled:false,children:[],appendChild(x){this.children.push(x)},replaceChildren(){this.children=[]},prepend(x){this.children.unshift(x)},click(){}} )}
const catalog={fixedRoutes:{test:{coords:[[37.5,127],[37.501,127]]}}};
const api={routes:[{result_code:0,summary:{distance:111,duration:12},sections:[{roads:[{name:'test',traffic_state:2,traffic_speed:15,vertexes:[127,37.5,127,37.501]}],guides:[{x:127,y:37.501,type:2,guidance:'우회전'}]}]}]};
const ctx={document:{getElementById:el,createElement:()=>el('new'+Math.random())},window:{addEventListener(){}},fetch:async url=>({ok:true,json:async()=>url==='/routes'?catalog:api}),URLSearchParams,URL,Blob,Date,Math,Number,String,Array,Object,JSON,setInterval:()=>1,clearInterval(){},setTimeout(){},confirm:()=>true};
vm.createContext(ctx);vm.runInContext(source,ctx);
(async()=>{await new Promise(r=>setImmediate(r));await el('request').onclick();assert.equal(el('calls').textContent,1);assert.match(el('status').textContent,/안내 1개/);el('start').onclick();assert.equal(el('count').textContent,1);assert.match(el('current').textContent,/우회전/);assert.equal(el('download').disabled,false);assert.match(el('log').children[0].innerHTML,/2 \/ 15/);console.log('Kakao mocked request, simulation, traffic and logging OK')})().catch(e=>{console.error(e);process.exitCode=1});
