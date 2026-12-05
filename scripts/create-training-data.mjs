// 仅显式执行的本地培训数据，不随应用启动注入。知华科技 https://www.zhuatech.cn/
import {readFileSync,writeFileSync,existsSync} from 'node:fs';
import {randomBytes,randomUUID} from 'node:crypto';
import {fileURLToPath} from 'node:url';
import {dirname,resolve,join} from 'node:path';
if(!process.argv.includes('--confirm-local-demo'))throw Error('仅限本地培训，请增加 --confirm-local-demo 明确确认');
const root=resolve(dirname(fileURLToPath(import.meta.url)),'..'),file=join(root,'var','training-accounts.json');
if(existsSync(file)){console.log('本地培训账号已创建；保留现有数据，不重复注入。');process.exit(0);}
const credential=JSON.parse(readFileSync(join(root,'var','local-credentials.json'),'utf8'));
async function api(token,path,body){const r=await fetch('http://127.0.0.1:18960/api'+path,{method:body===undefined?'GET':'POST',headers:{Authorization:'Bearer '+(token||''),'Content-Type':'application/json','Idempotency-Key':randomUUID()},body:body===undefined?undefined:JSON.stringify(body)});const data=await r.json();if(!r.ok)throw Error(path+': '+(data.error||r.status));return data;}
const admin=(await api(null,'/login',{username:credential.username,password:credential.password})).token;
const users=[];
for(const [username,name,role]of [['training.engineer','培训工程师','ENGINEER'],['training.finance','培训财务','FINANCE'],['training.supplier','培训服务商','SUPPLIER']]){
 const password=randomBytes(18).toString('base64url');const result=await api(admin,'/users',{username,name,role,password,supplier:'TRAINING-SUP-01'});users.push({username,name,role,password,id:result.id});
}
writeFileSync(file,JSON.stringify(users,null,2),{mode:0o600});
const engineer=(await api(null,'/login',{username:users[0].username,password:users[0].password})).token;
const finance=(await api(null,'/login',{username:users[1].username,password:users[1].password})).token;
const create=(kind,body)=>api(admin,'/entities/'+kind,body);
const act=(token,item,action,fields={})=>api(token,`/entities/${item.kind}/${item.id}/actions/${action}`,{...fields,version:item.version,reason:'本地培训流程演示，非真实业务'});
const project=await create('projects',{title:'培训｜园区终端维保服务',customer:'培训客户（虚构）',contact:'培训联系人（未配置真实电话）'});
const today=new Date(),end=new Date(today);end.setFullYear(end.getFullYear()+1);
const contract=await create('contracts',{title:'培训｜年度终端维保合同',projectId:project.id,startDate:today.toISOString().slice(0,10),endDate:end.toISOString().slice(0,10),maxServices:100,serviceScope:'培训用途：终端设备巡检、故障维修与配件更换'});
const asset=await create('assets',{title:'培训｜一层大厅服务终端',category:'PRODUCT',serial:'TRAINING-SN-001',manufacturer:'培训设备厂商',contractId:contract.id,selfSold:true});
await create('stock',{title:'培训｜电源适配器',sku:'TRAINING-PWR-01',warehouse:'培训备件仓',quantity:20});
const channel=await create('channels',{title:'培训｜客户服务台',code:'TRAINING-DESK',contact:'培训客服组'});
let formula=await create('formulas',{title:'培训｜上门维修结费 V1',base:80,hourRate:50,kmRate:2,description:'仅培训：基础上门费80元，工时50元/小时，里程2元/公里'});formula=await act(finance,formula,'ACTIVATE');
for(const [i,title]of ['显示屏无法点亮','终端定期巡检','网络接口故障'].entries()){
 let order=await create('orders',{title:'培训｜'+title,assetId:asset.id,supplier:'TRAINING-SUP-01',priority:i===0?'URGENT':'NORMAL',contact:'培训联系人',address:'培训园区一号楼',problem:title+'，用于本地操作培训，不代表真实工单',channelId:channel.id});
 order=await act(admin,order,'ASSIGN',{engineerId:users[0].id});
 if(i>0){order=await act(engineer,order,'ACCEPT');order=await act(engineer,order,'START');}
 if(i===2){order=await act(engineer,order,'SUBMIT',{report:'培训报告：检测接口并更换连接线，联机测试通过。',hours:2,distance:8});order=await act(admin,order,'CLOSE');let fee=await create('fees',{title:'培训｜网络接口维修结费',orderId:order.id,formulaId:formula.id,payeeType:'PERSON',extra:0});fee=await act(finance,fee,'APPROVE');await act(engineer,fee,'CONFIRM');}
}
await api(admin,'/logout',{});await api(engineer,'/logout',{});await api(finance,'/logout',{});
console.log('培训数据已通过正常业务接口创建；均以“培训”标注，未调用支付。账号位于 var/training-accounts.json。');
