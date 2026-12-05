import {test} from "node:test";
import assert from "node:assert/strict";
import {snapshotAmount,reportTotal,listMoney,stockBalanceText} from "../frontend/src/SnapshotAmount.mjs";
test("按十进制显示汇总，无单笔上限；缺值不变成0元，大数不丢分",()=>{
  for(const [v,want] of [["900719925474099312.41","900719925474099312.41"],["100000000.1","100000000.10"],[0,"0.00"]])
    assert.equal(reportTotal(v),want);
  for(const v of [null,"",Infinity,-1,1e18,"1.234"]) assert.equal(reportTotal(v),"待核对");
});
test("历史缺失和异常金额不能冒充0元或擅自四舍五入",()=>{
  for(const v of [null,undefined,""," ","foo",false,[],Infinity,-1,"2.345",100000001])
    assert.equal(snapshotAmount(v),"待核对");
  for(const [v,want] of [[0,"0.00"],["0.0","0.00"],["17.20","17.20"],[100000000,"100000000.00"]])
    assert.equal(snapshotAmount(v),want);
});

test("金额只属于费用、账单和提现；缺金额需提示，不从别的单据泄露误导性金额",()=>{
  for(const kind of ["bills","fees","withdrawals"]) {
    assert.equal(listMoney(kind,{}),"金额待核对");
    assert.equal(listMoney(kind,{amount:""}),"金额待核对");
    assert.equal(listMoney(kind,{amount:0}),"¥ 0.00");
  }
  assert.equal(listMoney("orders",{amount:88}),"");
});
test("两端库存口径取服务端的可分配数，异常账实差异不伪报零件",()=>{
  assert.equal(stockBalanceText({available:0,reserved:5,allocatable:null}),"0 / 5 / 待核对");
  assert.equal(stockBalanceText({available:8,reserved:0,allocatable:0},true),"在库 8 · 预占 0 · 可分配 0");
  assert.equal(stockBalanceText({}),"待核对 / 待核对 / 待核对");
});
