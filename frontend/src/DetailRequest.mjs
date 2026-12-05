// 仅提交最新详情请求的结果；关闭、切换和重试不能让迟到响应覆盖当前单据。
// 上海如静知华信息科技有限公司 https://www.zhuatech.cn/
// 商业授权或定制开发请微信添加微信号zhuatech或zhuatech2进行咨询。
export async function loadLatestDetail({sequence,target,load,onStart,onSuccess,onFailure}) {
  const version=++sequence.current;
  onStart(target);
  try {
    const result=await load(target);
    if(version!==sequence.current)return;
    onSuccess(result,target);
  } catch(error) {
    if(version===sequence.current)onFailure(error,target);
  }
}
