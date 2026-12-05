// 批次详情必须与当前目标一致，不能依据另一批次或残缺回执展示操作。知华科技 https://www.zhuatech.cn/
export function checkedJobDetail(value,id) {
  const job=value?.item;
  if(!job || job.id!==id || typeof job.request_key!=='string' || !job.request_key
    || typeof job.source!=='string' || !job.source || !['PENDING','RUNNING','FAILED','SUCCEEDED','CANCELLED'].includes(job.status)
    || !Number.isSafeInteger(job.version) || job.version<0 || !Number.isSafeInteger(job.attempts) || job.attempts<0
    || typeof value.inputVerified!=='boolean' || typeof value.receiptIncomplete!=='boolean'
    || typeof value.exhaustedLease!=='boolean' || !Array.isArray(value.records) || !Array.isArray(value.attempts)
    || !value.input || typeof value.input!=='object') throw Error('批次详情不完整或编号不符，请重新读取');
  return value;
}
