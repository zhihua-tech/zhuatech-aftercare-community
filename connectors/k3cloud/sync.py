"""独立部署的金蝶项目合同桥接。默认无调度、无网络服务、无自动同步。知华科技 https://www.zhuatech.cn/"""
import argparse
import sys
from bridge import ContractError, KINDS, batches, collect, digest, extract, require, validate_mapping
from transport import KingdeeReader, Receiver, read_file, save_new


def snapshot(mapping,rows):
    return {"format":1,"source":mapping["source"],"mappingDigest":digest(mapping),
            "rowsDigest":digest(rows),"rows":rows}


def verify(mapping,pack):
    require(isinstance(pack,dict) and set(pack)=={"format","source","mappingDigest","rowsDigest","rows"}
            and type(pack["format"]) is int and pack["format"]==1 and pack["source"]==mapping["source"]
            and pack["mappingDigest"]==digest(mapping) and pack["rowsDigest"]==digest(pack["rows"]),
            "快照与当前来源、映射或内容摘要不符")
    return collect(mapping,pack["rows"])


def main(argv=None):
    parser=argparse.ArgumentParser(description="金蝶云星空项目/合同只读同步；不会写回 ERP。")
    subs=parser.add_subparsers(dest="command",required=True)
    for name in ("extract","preview","apply"):
        p=subs.add_parser(name)
        p.add_argument("--mapping",required=True,help="实施人员确认的字段映射")
        p.add_argument("--snapshot",required=True,help="本机私有快照（extract 不覆盖现有文件）")
        if name=="extract":
            p.add_argument("--erp-config",required=True)
            p.add_argument("--read-erp",required=True,action="store_true",help="允许读取明确指定的账套")
        if name=="apply":
            p.add_argument("--receiver-config",required=True)
            p.add_argument("--apply-confirmed",required=True,action="store_true",help="向指定售后系统提交已核对的项目与合同")
    args=parser.parse_args(argv)
    try:
        mapping=validate_mapping(read_file(args.mapping,65536,False))
        if args.command=="extract":
            reader=KingdeeReader(read_file(args.erp_config,16384))
            rows=extract(mapping,reader)
            save_new(args.snapshot,snapshot(mapping,rows))
            print("提取完成，未提交："+", ".join(k+"="+str(len(rows[k])) for k in KINDS))
            return 0
        events=verify(mapping,read_file(args.snapshot,32*1024*1024))
        groups=list(batches(mapping,events))
        if args.command=="preview":
            print(f"本地校验通过：项目 {sum(e['kind']=='projects' for e in events)}，合同 {sum(e['kind']=='contracts' for e in events)}，批次 {len(groups)}；未访问网络。")
            return 0
        submit=Receiver(read_file(args.receiver_config,16384),mapping["source"])
        for n,group in enumerate(groups,1):
            print(f"批次 {n}/{len(groups)}：{group['batchId']}",flush=True)
            submit.send(group)
        print(f"全部 {len(groups)} 个批次已获取逐行成功回执；未写回金蝶。")
        return 0
    except ContractError as err:
        print("未完成："+str(err),file=sys.stderr)
    except (ValueError,OSError,OverflowError):
        print("未完成：请核对本机文件、地址、配置或权限，未输出私有数据。",file=sys.stderr)
    return 1


if __name__=="__main__":
    sys.exit(main())
