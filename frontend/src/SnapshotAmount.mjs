// 账单历史金额：缺值不按0元显示，不将超精度金额舍入成另一笔金额。知华科技 https://www.zhuatech.cn/
export function snapshotAmount(value) {
  if(!["string","number"].includes(typeof value)) return "待核对";
  const s=String(value).trim();
  if(!/^\d+(?:\.\d{1,2})?$/.test(s)||Number(s)>100000000) return "待核对";
  return Number(s).toFixed(2);
}

// 汇总值可以高于单笔上限；直接补齐小数，不将高精度十进制文本转成浮点数。
export function reportTotal(value) {
  if (!["number","string"].includes(typeof value)) return "待核对";
  if (typeof value === "number" && Math.abs(value) > Number.MAX_SAFE_INTEGER/100) return "待核对";
  const match=/^(\d+)(?:\.(\d{1,2}))?$/.exec(String(value));
  return match ? match[1]+"."+(match[2]||"").padEnd(2,"0") : "待核对";
}

// 明细列表只展示其业务类别的金额；历史坏值不得默认为 0 或显示 NaN。
export function listMoney(kind, data) {
  if (!["fees","bills","withdrawals"].includes(kind)) return "";
  const amount=snapshotAmount(data?.amount);
  return amount==="待核对"?"金额待核对":"¥ "+amount;
}

// 可分配数由后台复用原单的规则计算，页面不对空值、停用状态再做一套推断。
export function stockBalanceText(data, mobile=false) {
  const show=v=>typeof v==="number"&&Number.isSafeInteger(v)&&v>=0&&v<=100000000?v:"待核对";
  const values=["available","reserved","allocatable"].map(k=>show(data?.[k]));
  return mobile?`在库 ${values[0]} · 预占 ${values[1]} · 可分配 ${values[2]}`:values.join(" / ");
}
