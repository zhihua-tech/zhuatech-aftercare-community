// 上海如静知华信息科技有限公司 · https://www.zhuatech.cn/ 商业授权或定制开发请微信添加微信号zhuatech或zhuatech2进行咨询。
export const fields = [
  "工单行号",
  "累计领用",
  "已装机",
  "完好退库",
  "批准报废",
  "工程师实盘",
];
export const example = [
  {
    工单行号: "WO-01.1",
    累计领用: 10,
    已装机: 6,
    完好退库: 3,
    批准报废: 1,
    工程师实盘: 0,
  },
  {
    工单行号: "WO-02.1",
    累计领用: 12,
    已装机: 5,
    完好退库: 2,
    批准报废: 1,
    工程师实盘: 2,
  },
];
export const normal = "已平衡";
const fail = (message) => {
  throw new Error(message);
};
function time(s) {
  if (typeof s !== "string" || !/^\d{4}-\d\d-\d\dT\d\d:\d\d$/.test(s))
    fail("时间格式须为 YYYY-MM-DDTHH:mm");
  const ms = Date.parse(s + ":00Z");
  if (!Number.isFinite(ms) || new Date(ms).toISOString().slice(0, 16) !== s)
    fail("日期或时分不存在");
  return ms;
}
function integer(s, min = 0, max = 1000000000000) {
  if (!Number.isSafeInteger(s) || s < min || s > max)
    fail("应为 " + min + " 到 " + max + " 的整数");
  return s;
}
function normalize(s) {
  return s.normalize("NFKC").trim().replace(/\s+/gu, " ").toUpperCase();
}
function interval(row) {
  const start = time(row[fields[2]]),
    end = time(row[fields[3]]),
    pad = 0;
  if (end <= start) fail("结束须晚于开始");
  return { start, end, pad };
}
export function reconcile(records) {
  if (!Array.isArray(records) || !records.length || records.length > 500)
    fail("请输入 1 到 500 行记录");
  if (new TextEncoder().encode(JSON.stringify(records)).length > 1048576)
    fail("批次超出 1 MiB");
  const seen = new Set();
  for (const [i, r] of records.entries()) {
    if (
      !r ||
      Array.isArray(r) ||
      typeof r !== "object" ||
      Object.keys(r).length !== fields.length
    )
      fail("第 " + (i + 1) + " 行字段不匹配");
    for (const [j, f] of fields.entries()) {
      const v = r[f];
      if (
        !Object.hasOwn(r, f) ||
        typeof v !== typeof example[0][f] ||
        (typeof v === "string" &&
          (v.length > 100 ||
            /[\x00-\x1f\x7f]/.test(v) ||
            (!v.trim() && j !== -1)))
      )
        fail("第 " + (i + 1) + " 行：请核对" + f);
    }
    const key = normalize(r[fields[0]]);
    if (seen.has(key)) fail("第 " + (i + 1) + " 行编号重复");
    seen.add(key);
  }
  const rows = records
    .map((r, i) => {
      const [id, a, b, c, d, e] = fields.map((k) => r[k]);
      try {
        const open = integer(a) - integer(b) - integer(c) - integer(d),
          gap = integer(e) - open;
        if (open < 0) fail("装机、退库和报废合计超过领用量");
        return [
          gap ? "盘点不符" : open ? "待归还" : "已平衡",
          "账面在手 " + open + " 件，盘差 " + gap + " 件",
          gap ? "核对出入库及报废单" : open ? "办理余料退库" : "核对结费材料",
        ];
      } catch (error) {
        fail("第 " + (i + 1) + " 行：" + error.message);
      }
    })
    .map((v, i) => [records[i][fields[0]], ...v]);
  const risk = rows.filter((x) => x[1] !== normal).length;
  let summary = "全部 " + rows.length + " 条 · 需关注 " + risk + " 条";

  return { rows, summary, risk };
}
export function csv(rows) {
  return (
    "\uFEFF" +
    rows
      .map((row) =>
        row
          .map((v) => {
            const s = String(v);
            return (
              '"' +
              (/^[=+@\-]/.test(s.trimStart()) ? "'" : "") +
              s.replaceAll('"', '""') +
              '"'
            );
          })
          .join(","),
      )
      .join("\r\n") +
    "\r\n"
  );
}
if (typeof document !== "undefined") {
  const $ = (name) => document.getElementById(name);
  const batch = $("batch"),
    feedback = $("feedback"),
    output = $("output"),
    scope = $("scope");
  let state,
    selection,
    version = 0;
  function reset() {
    version++;
    state = selection = null;
    feedback.textContent = "";
    output.hidden = true;
    $("results").replaceChildren();
  }
  function show() {
    selection = state.rows.filter(
      (row) => scope.value === "all" || row[1] !== normal,
    );
    $("results").replaceChildren(
      ...selection.map((row) => {
        const tr = document.createElement("tr");
        for (const val of row) {
          const td = document.createElement("td");
          td.textContent = val;
          tr.append(td);
        }
        return tr;
      }),
    );
    $("export").disabled = !selection.length;
    $("summary").textContent =
      state.summary + " · 当前显示 " + selection.length + " 条";
    output.hidden = false;
  }
  $("example").onclick = () => {
    reset();
    batch.value = JSON.stringify(example, null, 2);
  };
  $("clear").onclick = () => {
    reset();
    batch.value = "";
    batch.focus();
  };
  batch.oninput = reset;
  scope.onchange = () => {
    if (state) show();
  };
  $("file").onchange = async (event) => {
    const input = event.target,
      file = input.files[0];
    input.value = "";
    if (!file) return;
    reset();
    const seq = version;
    try {
      if (file.size > 1048576) fail("文件大于 1 MiB");
      const value = new TextDecoder("utf-8", { fatal: true }).decode(
        await file.arrayBuffer(),
      );
      if (seq === version) {
        batch.value = value;
        feedback.textContent = "已读入，请执行核对。";
      }
    } catch {
      if (seq === version)
        feedback.textContent = "请检查文件编码及大小（UTF-8，最多 1 MiB）。";
    }
  };
  $("check").onclick = () => {
    reset();
    try {
      if (new TextEncoder().encode(batch.value).length > 1048576)
        fail("输入超过 1 MiB");
      let data;
      try {
        data = JSON.parse(batch.value);
      } catch {
        fail("无法解析 JSON，请检查引号和分隔符");
      }
      state = reconcile(data);
      scope.value = "all";
      show();
    } catch (e) {
      feedback.textContent = e.message;
    }
  };
  $("export").onclick = () => {
    if (!selection?.length) return;
    const body = csv([["编号", "判断", "依据", "建议处理"], ...selection]);
    const a = document.createElement("a");
    a.href = URL.createObjectURL(
      new Blob([body], { type: "text/csv;charset=utf-8" }),
    );
    a.download = "handover.csv";
    a.click();
    setTimeout(() => URL.revokeObjectURL(a.href), 3000);
  };
  window.addEventListener("pagehide", () => {
    $("clear").click();
  });
}
