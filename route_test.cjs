const assert=require('node:assert/strict');
global.self=global;
require(process.argv[2]);
async function test(tags,mode,reverse=false){
  global.fetch=async()=>({ok:true,json:async()=>[[tags,[1,0,0],[2,0,.01],[3,0,.02]]]});
  let result;
  global.postMessage=x=>result=x;
  const points=[[0,.002],[0,.018]];
  await self.onmessage({data:{points:reverse?points.reverse():points,mode}});
  return result;
}
(async()=>{
  const road={highway:'primary',oneway:'yes'};
  assert.ok((await test(road,'car')).distance>1700);
  assert.ok((await test(road,'car',true)).error);
  assert.ok((await test(road,'walk',true)).line);
  assert.ok((await test({...road,'oneway:bicycle':'no'},'bike',true)).line);
  assert.ok((await test({highway:'cycleway'},'car')).error);
  assert.ok((await test({highway:'cycleway'},'bike')).line);
  assert.ok((await test({highway:'footway',access:'private'},'walk')).error);
  console.log('Route profiles passed');
})().catch(e=>{console.error(e);process.exit(1)});
