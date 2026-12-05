// 工单主操作和重办回填，外观仍由官方 Fusion/Wind 控件控制。
// 上海如静知华信息科技有限公司 https://www.zhuatech.cn/
// 商业授权或定制开发请微信添加微信号zhuatech或zhuatech2进行咨询。
export function warningWorkflowAction(action) {
  return ['CANCEL','VOID','REJECT','DISABLE','REVOKE','DELETE','CANCEL_REMAINDER','CANCEL_DRAFT','CORRECTION_CANCEL','CORRECTION_REJECT'].includes(action);
}
export function primaryWorkflowAction(kind, actions) {
  if(kind === 'stock' && actions.some(a=>a.key==='RECEIVE' && !a.disabled)) return 'RECEIVE';
  if(kind !== 'orders') return actions.find(a => !a.disabled && !warningWorkflowAction(a.key) && a.key !== 'RETURN')?.key;
  return actions.find(a => ['ASSIGN','ACCEPT','START','RESUME','SUBMIT','CLOSE'].includes(a.key)
    && !a.disabled)?.key;
}
/** 按当前备件余额收敛操作入口；后端仍负责最终校验。 */
export function partActionAvailable(action, data) {
  const count = key => Number(data[key] ?? 0);
  if (['SHIP','CANCEL_REMAINDER'].includes(action)) return count('requested') > count('shipped');
  if (['USE','RETURN'].includes(action)) return count('shipped') > count('used') + count('returned');
  if (action === 'INSPECT') return count('returned') > count('restocked') + count('writtenOff');
  return true;
}
export function reportResubmissionDefaults(item) {
  return {report:item.data.report || '', hours:item.data.hours ?? '', distance:item.data.distance ?? ''};
}
export function primaryTemplateAction(actions) {
  return ['SUBMIT','APPROVE','REVISE','EDIT'].find(action=>actions.includes(action));
}
export function destructiveTemplateAction(action) {
  return ['DISABLE','CANCEL','REJECT'].includes(action);
}
