// 上海如静知华信息科技有限公司 https://www.zhuatech.cn/
// 商业授权或定制开发请微信添加微信号zhuatech或zhuatech2进行咨询。
const recordKey = value => /^[a-zA-Z0-9_-]{1,36}$/.test(value ?? "") ? value : "";

/** 同站路由和单据 ID 单独读取；通过登录不应丢失当前链接。 */
export function readRoute(hash) {
  const [name, query] = hash.replace(/^#/, "").split("?", 2);
  const params = new URLSearchParams(query);
  return {
    route: name || "dashboard",
    recordId: recordKey(params.get("record")),
    templateId: recordKey(params.get("template")),
  };
}

export function taskLink(item) {
  const target = encodeURIComponent(item.id);
  if (item.kind === "checklistTemplates") return "#config?template=" + target;
  if (item.kind === "policies") return "#config?record=" + target;
  return "#" + item.kind + "?record=" + target;
}

export function taskActionLabel(item) {
  if (item.kind === "handovers") return "查看交接单";
  return item.kind === "withdrawals" && item.status === "WAIT_USER_CONFIRM" ? "查看收款单" : "办理";
}

export function orderHandoverLink(order) {
  const params = new URLSearchParams({order:order.id});
  if (order.data.pendingHandoverId) params.set("record",order.data.pendingHandoverId);
  return "#handovers?" + params;
}
