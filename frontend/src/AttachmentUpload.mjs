// 附件上传确认与页面内幂等重试，不将网络异常视为保存失败后盲目重建。
// 上海如静知华信息科技有限公司 https://www.zhuatech.cn/
// 商业授权或定制开发请微信添加微信号zhuatech或zhuatech2进行咨询。
export function createAttachmentUploader({token,onUnauthorized,fetcher=(...args)=>fetch(...args)}){
  const pending=new Map();
  return async function upload(recordId,file,receipt=null){
    if(!file || file.size<=0 || file.size>4*1024*1024 || !/\.(pdf|png|jpe?g)$/i.test(file.name))throw Error('仅支持非空 PDF / PNG / JPEG，单个文件不超过 4 MB');
    const session=token();
    const fields=receipt?['version','packetId','channel','reference','outcome','receiptDate','reason'].map(k=>[k,String(receipt[k]??'')]):[];
    const identity=JSON.stringify([session,recordId,fields,file.name,file.size,file.lastModified,file.type]);
    let key=pending.get(identity);
    if(!key){
      if(pending.size>=128)throw Error('未确认上传过多，请先核对已上传文件后刷新页面');
      key=crypto.randomUUID();pending.set(identity,key);
    }
    const body=new FormData();body.append('file',file);
    fields.forEach(([k,v])=>body.append(k,v));
    const path=receipt?'/api/entities/bills/'+encodeURIComponent(recordId)+'/channel-receipts':'/api/attachments/'+encodeURIComponent(recordId);
    let response;
    try{response=await fetcher(path,{
      method:'POST',headers:{Authorization:'Bearer '+session,'Idempotency-Key':key},body,signal:AbortSignal.timeout(60000),
    });}catch{throw Error('上传超时或网络中断，结果尚未确认。请重选同一文件重试，勿另建重复附件。');}
    let data;
    try{data=await response.json();}catch{
      if(!response.ok && response.status<500){
        pending.delete(identity);
        if(response.status===401)onUnauthorized();
        throw Error(response.status===401?'登录已失效，请重新登录':response.status===413?'附件超过服务允许的大小，请缩小后重试':'上传被服务拒绝（HTTP '+response.status+'），请检查文件后重试');
      }
      throw Error('上传响应格式异常，结果尚未确认。请重选同一文件重试。');
    }
    if(!response.ok){
      if(response.status<500)pending.delete(identity);
      if(response.status===401)onUnauthorized();
      throw Error(data?.error||'上传未完成，请重试');
    }
    if(!data||typeof data.id!=='string'||!data.id)throw Error('未收到有效的附件保存结果，请重选同一文件重试。');
    if(receipt&&(data.kind!=='channelReceipts'||data.data?.receiptBillId!==recordId||data.data?.packetId!==receipt.packetId))
      throw Error('登记回执与当前账单或资料版本不符，请先查询原账单。');
    pending.delete(identity);
    return data;
  };
}
