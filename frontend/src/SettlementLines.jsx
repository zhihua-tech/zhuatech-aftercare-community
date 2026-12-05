import React, { useState, useEffect } from "react";
import { Button, Table, Pagination, Dialog, Message } from "@alifd/next";
import {snapshotAmount} from "./SnapshotAmount.mjs";
// 上海如静知华信息科技有限公司 https://www.zhuatech.cn/
// 商业授权或定制开发请微信添加微信号zhuatech或zhuatech2进行咨询。
const categories = {
  TRANSPORT: "交通",
  LODGING: "住宿",
  MATERIAL: "临时材料",
  OTHER: "其他",
};
export default function SettlementLines({
  item,
  open,
  download,
  onDialogChange,
}) {
  const [page, setPage] = useState(1),
    [detail, setDetail] = useState(null);
  useEffect(() => {
    onDialogChange(Boolean(detail));
    return () => onDialogChange(false);
  }, [detail, onDialogChange]);
  const raw = Array.isArray(item.data.feeLines) ? item.data.feeLines : [];
  const lines = raw.filter(row => row && typeof row==="object" && !Array.isArray(row));
  const visibleLines=lines.slice((page-1)*20,page*20);
  const orderLink=l=>l.orderId?<Button text type="primary" className="record-link" onClick={()=>open(l.orderId,"orders")}>{l.orderTitle||l.orderId}</Button>:"未留存来源工单";
  const rowActions=l=><div className="row-actions">
    <Button text type="primary" disabled={!l.feeId} onClick={()=>open(l.feeId,"fees")}>打开原费用</Button>
    <Button text type="primary" onClick={()=>setDetail(l)}>查看非标明细</Button>
  </div>;
  useEffect(()=>{setPage(1);setDetail(null);},[item.id]);
  return (
    <section className="detail-section">
      <h3>归集费用快照</h3>
      <p className="muted">
        保留生成本单时的费用和非标明细。打开原费用可能看到后续更正，不会改写此处历史快照。
      </p>
      {!Array.isArray(item.data.feeLines) && (
        <Message type="warning">
          历史单据未保存费用明细快照，请通过关联费用和审计记录核对。
        </Message>
      )}
      {lines.length!==raw.length && <Message type="warning">存在无法读取的费用快照行，请核对原单。</Message>}
      <Table
        dataSource={visibleLines}
        primaryKey="feeId"
        hasBorder={false}
        className="scroll-table desktop-record-table"
        fixedHeader
        maxBodyHeight={420}
        emptyContent="没有可用的费用快照"
      >
        <Table.Column title="序号" width={65} cell={(_,i)=>(page-1)*20+i+1}/>
        <Table.Column
          title="关联工单"
          width={240}
          cell={(_, i, l) => orderLink(l)}
        />
        <Table.Column title="工时" dataIndex="hours" width={80} />
        <Table.Column title="里程（公里）" dataIndex="distance" width={100} />
        <Table.Column
          title="非标费用（元）"
          dataIndex="extra"
          width={120}
          cell={snapshotAmount}
        />
        <Table.Column
          title="结费金额（元）"
          dataIndex="amount"
          width={120}
          cell={snapshotAmount}
        />
        <Table.Column
          title="操作"
          width={180}
          cell={(_, i, l) => rowActions(l)}
        />
      </Table>
      <div className="mobile-record-list">{visibleLines.length ? visibleLines.map((l,i)=><article key={l.feeId||i}>
        <div className="mobile-record-heading">{orderLink(l)}<strong>{snapshotAmount(l.amount)} 元</strong></div>
        <p>工时：{l.hours??"未留存"} · 里程：{l.distance??"未留存"} 公里 · 非标费用：{snapshotAmount(l.extra)} 元</p>
        {rowActions(l)}
      </article>):<p>没有可用的费用快照</p>}</div>
      {lines.length > 0 && (
        <div className="pagination">
          <span>共 {lines.length} 笔费用</span>
          <Pagination
            current={page}
            pageSize={20}
            total={lines.length}
            onChange={setPage}
          />
        </div>
      )}
      <Dialog
        title="非标费用历史快照"
        visible={Boolean(detail)}
        style={{ width: "min(980px, 95vw)" }}
        className="editor"
        footer={<Button onClick={() => setDetail(null)}>关闭明细</Button>}
        onClose={() => setDetail(null)}
        shouldLockScroll
      >
        {detail && (
          <>
            <p>
              {detail.orderTitle} · 非标费用（元）：{snapshotAmount(detail.extra)} · 结费金额（元）：{snapshotAmount(detail.amount)}
            </p>
            {Number(detail.extra) > 0 && !detail.expenseLines?.length && (
              <Message type="notice">
                该笔费用当时只保存了汇总金额，没有结构化非标明细；不能根据现在的数据补写历史。
              </Message>
            )}
            <Table
              dataSource={Array.isArray(detail.expenseLines)?detail.expenseLines.filter(l=>l&&typeof l==="object"):[]}
              primaryKey="lineNo"
              hasBorder={false}
              className="scroll-table"
              emptyContent="没有结构化非标费用明细"
            >
              <Table.Column
                title="类别"
                width={90}
                cell={(_, i, l) => categories[l.category] || l.category}
              />
              <Table.Column
                title="费用说明"
                dataIndex="description"
                width={220}
              />
              <Table.Column title="数量" dataIndex="quantity" width={80} />
              <Table.Column
                title="单价（元）"
                dataIndex="unitPrice"
                width={110}
                cell={snapshotAmount}
              />
              <Table.Column
                title="金额（元）"
                dataIndex="amount"
                width={110}
                cell={snapshotAmount}
              />
              <Table.Column
                title="凭证 / 说明"
                width={230}
                cell={(_, i, l) => (
                  <>
                    {(Array.isArray(l.attachments)?l.attachments:[]).filter(f=>f?.id).map((f) => (
                      <div key={f.id}>
                        <Button
                          text
                          type="primary"
                          className="record-link"
                          onClick={async () => {
                            try {
                              await download("/attachments/" + f.id, f.name);
                            } catch (e) {
                              Message.error(e.message);
                            }
                          }}
                        >
                          {f.name}
                        </Button>
                      </div>
                    ))}
                    {l.evidenceNote && <p>{l.evidenceNote}</p>}
                  </>
                )}
              />
            </Table>
            <p className="muted">
              凭证下载仍检查原费用的访问权限。这是业务费用快照，不是发票或到账证明。
            </p>
          </>
        )}
      </Dialog>
    </section>
  );
}
