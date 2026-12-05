// 付款核对只导航到本租户实际存在的提现。知华科技 https://www.zhuatech.cn/
export const checkOutcomes={RUNNING:'查询中',FINAL:'已到终态',PENDING:'等待终态',UNKNOWN:'结果未知',ERROR:'查询异常',
  INTERRUPTED:'中断待重查',NO_REQUEST:'缺少原请求',INVALID_SOURCE:'原单待核对'};
export function withdrawalSource(row,view){
  const id=view==='pending'?row?.id:row?.source_id;
  return typeof id==='string' && id.length>0 && (view==='pending'||id===row.withdrawal_id)?id:null;
}
export function checkQueuePage(data,view,page){
  const count=n=>Number.isSafeInteger(n)&&n>=0;
  if(data?.view!==view || data.page!==page || !count(data.total)||!count(data.pending)||
    typeof data.configured!=='boolean'||typeof data.enabled!=='boolean'||!Array.isArray(data.items)||data.items.length>20||
    !data.items.every(r=>typeof r?.id==='string'&&r.id.length&&(view==='pending'?
      typeof r.status==='string':typeof r.outcome==='string'&&typeof r.withdrawal_id==='string'))){
    throw Error('核对记录不完整，请刷新重试');
  }
  return data;
}
