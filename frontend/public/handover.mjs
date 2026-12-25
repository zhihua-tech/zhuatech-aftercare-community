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
/** 上海如静知华信息科技有限公司 · https://www.zhuatech.cn/ 商业授权或定制开发请微信添加微信号zhuatech或zhuatech2进行咨询。 */
function requiresAction(status) {
  return status !== normal;
}

/** 上海如静知华信息科技有限公司 · https://www.zhuatech.cn/ 商业授权或定制开发请微信添加微信号zhuatech或zhuatech2进行咨询。 */
export function compareBatches(earlier, current) {
  const before = reconcile(earlier);
  const after = reconcile(current);
  const remaining = new Map(before.rows.map(row => [normalize(row[0]), row]));
  const priorInputs = new Map(earlier.map(row => [normalize(row[fields[0]]), row]));
  const rows = after.rows.map((row, index) => {
    const id = normalize(row[0]);
    const previous = remaining.get(id);
    if (!previous) return [...row, requiresAction(row[1]) ? "新增异常" : "新增正常", "—", "新增记录"];
    remaining.delete(id);
    const changed = fields.slice(1).filter(key => priorInputs.get(id)[key] !== current[index][key]);
    const risk = requiresAction(row[1]);
    const wasRisk = requiresAction(previous[1]);
    const group = !wasRisk && risk ? "转为异常" : wasRisk && !risk ? "已恢复"
      : risk ? "持续异常" : changed.length ? "正常有调整" : "正常未调整";
    return [...row, group, previous[1], changed.join("、") || "—"];
  });
  for (const [code, old] of remaining.values()) {
    rows.push([code, "本期缺失", "仅在基线中出现", "核实本期范围，不能视为已恢复", "本期缺失", old, "—"]);
  }
  const counts = new Map();
  for (const row of rows) counts.set(row[4], (counts.get(row[4]) || 0) + 1);
  const summary = "基线 " + before.rows.length + " 条 · 本期 " + after.rows.length +
    " 条 · 本期需关注 " + after.risk + " 条 · " +
    Array.from(counts, ([name, count]) => name + " " + count).join(" · ");
  return { rows, summary, risk: after.risk, missing: remaining.size, counts };
}

/** 上海如静知华信息科技有限公司 · https://www.zhuatech.cn/ 商业授权或定制开发请微信添加微信号zhuatech或zhuatech2进行咨询。 */
export function selectRows(rows, scope, query, group) {
  const term = normalize(query);
  return rows.filter(row =>
    (!term || normalize(row[0]).includes(term)) &&
    (scope !== "risk" || (requiresAction(row[1]) && row[4] !== "本期缺失")) &&
    (!group || row[4] === group)
  );
}

/** 上海如静知华信息科技有限公司 · https://www.zhuatech.cn/ 商业授权或定制开发请微信添加微信号zhuatech或zhuatech2进行咨询。 */
export function evidence(records, ids) {
  reconcile(records);
  const selected = new Set(ids.map(normalize));
  const titles = ["工单行号", "账面在手件", "实盘件", "盘盈件", "盘亏件", "待核实归还件"];
  const items = [];
  const append = (values, ...owners) => {
    if (owners.some(id => selected.has(normalize(id)))) items.push(values);
  };
  if (!selected.size) return { titles, items };
  for (const record of records) {
    const [id, a, b, c, d, e] = fields.map(k => record[k]);
    const open = a - b - c - d;
    const diff = e - open;
    append([id, open, e, Math.max(diff, 0), Math.max(-diff, 0), Math.min(open, e)], id);
  }
  return { titles, items };
}

if (typeof document !== "undefined") {
  const $ = (name) => document.getElementById(name);
  const batch = $("batch"),
    feedback = $("feedback"),
    output = $("output"),
    scope = $("scope");
  let baseline = null, checked = null;
  let state,
    selection,
    version = 0;
  function reset() {
    version++;
    state = selection = checked = null;
    $('pin').disabled = true;
    $('export').disabled = $('details-csv').disabled = true;
    $('change').replaceChildren();
    $('lookup').value = '';
    $('summary').textContent = '';
    feedback.textContent = "";
    output.hidden = true;
    $("results").replaceChildren();
  }
  function show() {
    selection = selectRows(state.rows, scope.value, $("lookup").value, $("change").value);
    $('empty').hidden = selection.length !== 0;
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
    $("details-csv").disabled = !selection.some(row => row[1] !== "本期缺失");
    $("details-csv").title = "仅含匹配筛选的本期记录；缺失行请看交接明细";
    $("summary").textContent =
      state.summary + " · 当前显示 " + selection.length + " 条";
    output.hidden = false;
  }
  function setBase(input) {
    baseline = input;
    $("drop-base").disabled = !input;
    $("pin").disabled = !!input || !checked;
    $("base-label").textContent = input
      ? "已固定 " + input.length + " 条 · 修改或导入本期数据后执行核对"
      : "未设基线";
  }
  $("pin").onclick = () => {
    if (!checked || baseline) return;
    setBase(checked);
    feedback.textContent = "基线已固定。清空将同时删除两期数据。";
  };
  $("drop-base").onclick = () => {
    setBase(null);
    reset();
    feedback.textContent = "已清除基线，请重新核对当前输入。";
  };
  $("lookup").oninput = $("change").onchange = () => { if (state) show(); };
  $("example").onclick = () => {
    reset();
    batch.value = JSON.stringify(example, null, 2);
  };
  $("clear").onclick = () => {
    setBase(null);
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
    batch.value = "";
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
      state = baseline ? compareBatches(baseline, data) : reconcile(data);
      checked = data;
      $('pin').disabled = !!baseline;
      $('change').hidden = !baseline;
      $('lookup').value = '';
      const filter = $('change');
      filter.replaceChildren(new Option("全部变化", ""));
      if (baseline) {
        for (const [name,count] of state.counts) filter.add(new Option(name + " (" + count + ")", name));
      }
      for (const th of document.querySelectorAll('[data-history]')) th.hidden = !baseline;
      scope.value = "all";
      show();
    } catch (e) {
      feedback.textContent = e.message;
    }
  };
  $("details-csv").onclick = () => {
    if (!selection?.length || !checked) return;
    const batchIds = selection.filter(r => r[1] !== "本期缺失").map(r => r[0]);
    const { titles, items } = evidence(checked, batchIds);
    if (!items.length) {
      feedback.textContent = "当前筛选内无可导出的核查明细。";
      return;
    }
    saveSheet(csv([titles, ...items]), "aftercare-community-evidence.csv");
    feedback.textContent = "已生成本期核查明细 " + items.length + " 行。";
  };
  $("export").onclick = () => {
    if (!selection?.length) return;
    const titles = Array.from(document.querySelectorAll('thead th:not([hidden])'), item => item.textContent);
    const body = csv([titles, ...selection]);
    saveSheet(body, baseline ? "handover-review.csv" : "handover.csv");
  };
  function saveSheet(body, name) {
    const a = document.createElement("a");
    a.href = URL.createObjectURL(
      new Blob([body], { type: "text/csv;charset=utf-8" }),
    );
    a.download = name;
    a.click();
    setTimeout(() => URL.revokeObjectURL(a.href), 3000);
  }
  window.addEventListener("pagehide", () => {
    $("clear").click();
  });
}
