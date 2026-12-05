"""仅合成资料和本机传输，不使用客户账套、密钥或业务。知华科技 https://www.zhuatech.cn/"""
import contextlib
import copy
import hashlib
import hmac
import http.server
import io
import json
import os
import tempfile
import threading
import unittest
from pathlib import Path
from bridge import ContractError, FIELDS, batches, collect, digest, encode, event, extract, revision, validate_mapping
from sync import main, snapshot, verify
from transport import Receiver, base_url, decode, read_file, save_new

ROOT=Path(__file__).resolve().parent
MAPPING=ROOT/"mapping.example.json"


def settings():
    return read_file(MAPPING,65536,False)


def fixture():
    return {"projects":[[1,7,1,"C","A","培训服务项目","示例企业","实施岗"],
                        [2,7,1,"C","B","历史停用项目","示例企业","实施岗"]],
            "contracts":[[1,7,1,"C","A","培训维保合同",1,"2020-01-01","2099-12-31",5,"保内维修"],
                         [2,7,1,"C","B","历史停用合同",2,"2019-01-01","2020-12-31",2,"巡检"]]}


class MappingTests(unittest.TestCase):
    def test_mapping_and_separate_ids(self):
        all_events=collect(settings(),fixture())
        self.assertEqual([e["externalId"] for e in all_events],["P:1","P:2","C:1","C:2"])
        self.assertEqual(all_events[2]["data"]["externalProjectId"],"P:1")
        self.assertEqual(all_events[3]["data"]["status"],"DISABLED")

    def test_query_cursor_and_truncated_pages(self):
        m=settings(); rows=fixture(); seen=[]
        def fetch(q):
            kind="contracts" if q["FormId"].endswith("Contract") else "projects"
            cursor=int(q["FilterString"].split(">")[-1])
            self.assertEqual(q["OrderString"],"FID ASC")
            self.assertEqual(q["StartRow"],0)
            self.assertIn("=7 AND FID>",q["FilterString"])
            self.assertEqual(q["FieldKeys"],",".join(m["forms"][kind]["fields"][k] for k in FIELDS[kind]))
            seen.append((kind,cursor))
            return [r for r in rows[kind] if r[0]>cursor][:1]
        self.assertEqual(extract(m,fetch,90),rows)
        self.assertEqual(seen,[("projects",0),("projects",1),("projects",2),("contracts",0),("contracts",1),("contracts",2)])

    def test_repeated_key_and_wrong_schema(self):
        with self.assertRaisesRegex(ContractError,"未严格递增"):
            extract(settings(),lambda q:[fixture()["projects"][0]])
        cfg=settings();cfg["forms"]["projects"]["fields"]["customer"]="FName; DROP"
        with self.assertRaises(ContractError):
            validate_mapping(cfg)

    def test_org_status_reference_and_numeric_are_strict(self):
        for index,bad in ((0,False),(1,8),(2,1.5),(3,"NEW"),(4,None),(6,999),(8,"2026-55-01"),(9,-1)):
            rows=fixture();rows["contracts"][0][index]=bad
            with self.subTest(index=index),self.assertRaisesRegex(ContractError,"contracts 第 1 行"):
                collect(settings(),rows)
        rows=fixture();rows["contracts"][0][6]=2
        with self.assertRaisesRegex(ContractError,"项目已停用"):collect(settings(),rows)
        rows=fixture();rows["projects"][0][3]="D"
        self.assertEqual(event("projects",rows["projects"][0],settings())["data"]["status"],"DISABLED")

    def test_time_revision_no_fractional_loss_or_local_clock_dependency(self):
        values=[revision(t,"shanghaiTimestamp") for t in ["2026-11-29 08:01:02.123","2026-11-29T00:01:02.123Z","2026-11-29T08:01:02.123+08:00"]]
        self.assertEqual(len(set(values)),1)
        for bad in ["2026-11-29","2026-11-29 08:01:02.1231","invalid",1]:
            with self.assertRaises(ContractError):revision(bad,"shanghaiTimestamp")

    def test_batch_limits_deterministic_cross_run_and_no_hidden_delete(self):
        m=settings(); rows=fixture()
        rows["projects"]=[[i,7,3,"C","A","一"*180,"二"*180,"三"*180] for i in range(1,251)]
        groups=list(batches(m,collect(m,rows)))
        self.assertTrue(all(len(b["events"])<=100 and len(encode(b))<=180000 for b in groups))
        self.assertEqual(sum(len(b["events"]) for b in groups),252)
        self.assertEqual(groups,list(batches(m,collect(m,rows))))
        self.assertEqual({e["kind"] for e in groups[-1]["events"]},{"contracts"})
        self.assertEqual(list(batches(m,collect(m,{"projects":[],"contracts":[]}))),[])

    def test_snapshot_config_and_contents_must_match(self):
        m=settings(); sf=snapshot(m,fixture());self.assertEqual(len(verify(m,sf)),4)
        for key in ("source","mappingDigest","rowsDigest"):
            altered=copy.deepcopy(sf);altered[key]="changed"
            with self.assertRaises(ContractError):verify(m,altered)
        changed=settings();changed["organization"]=8
        with self.assertRaises(ContractError):verify(changed,sf)

    def test_private_files_no_overwrite_and_offline_preview(self):
        with tempfile.TemporaryDirectory() as stage:
            file=Path(stage)/"snapshot.json"
            save_new(file,snapshot(settings(),fixture()))
            self.assertEqual(file.stat().st_mode & 0o777,0o600)
            with self.assertRaises(FileExistsError):save_new(file,{})
            out=io.StringIO()
            with contextlib.redirect_stdout(out):
                self.assertEqual(main(["preview","--mapping",str(MAPPING),"--snapshot",str(file)]),0)
            self.assertNotIn("示例企业",out.getvalue())
            file.chmod(0o644)
            with self.assertRaises(ContractError):read_file(file,65536)
            with self.assertRaises(ContractError):decode(b'{"version":1,"version":2}')

    def test_network_scheme_and_credentials(self):
        for url in ["http://remote.invalid","https://user:pw@example.invalid","https://example.invalid/?key=x",""]:
            with self.assertRaises(ContractError):base_url(url,True)
        with self.assertRaises(ContractError):base_url("http://127.0.0.1",False)
        self.assertEqual(base_url("https://kingdee.example.invalid/K3Cloud/"),"https://kingdee.example.invalid/K3Cloud")

    def test_real_loopback_signed_submission_and_refusal_of_redirect_or_unconfirmed_lines(self):
        secret=os.urandom(32).hex(); seen=[]; mode=["ok"]
        class Handler(http.server.BaseHTTPRequestHandler):
            def log_message(self,*args):pass
            def do_POST(self):
                seen.append(self.path)
                raw=self.rfile.read(int(self.headers["Content-Length"]));body=decode(raw);ts=self.headers["X-Timestamp"]
                to_sign="\n".join(["v1","POST",self.path,body["source"],ts,hashlib.sha256(raw).hexdigest()])
                if not hmac.compare_digest(self.headers["X-Signature"],hmac.new(secret.encode(),to_sign.encode(),hashlib.sha256).hexdigest()):
                    self.send_error(403);return
                if mode[0]=="redirect":
                    self.send_response(307);self.send_header("Location","/wrong");self.end_headers();return
                receipts=[{"externalId":e["externalId"],"id":"local-ref","duplicate":False} for e in body["events"]]
                result={"source":body["source"],"request_key":body["batchId"],"status":"SUCCEEDED","result":{"results":receipts}}
                if mode[0]=="failed":result["status"]="FAILED"
                if mode[0]=="truncated":receipts.pop()
                self.send_response(202);self.end_headers();self.wfile.write(encode(result))
        server=http.server.ThreadingHTTPServer(("127.0.0.1",0),Handler)
        thread=threading.Thread(target=server.serve_forever,daemon=True);thread.start()
        try:
            source=settings()["source"]
            r=Receiver({"baseUrl":f"http://127.0.0.1:{server.server_port}","secret":secret,"source":source},source)
            batch=next(batches(settings(),collect(settings(),fixture())))
            r.send(batch)
            for bad in ("redirect","truncated","failed"):
                mode[0]=bad
                with self.assertRaises(ContractError):r.send(batch)
            self.assertEqual(seen,[Receiver.PATH]*4)
        finally:
            server.shutdown();server.server_close();thread.join(3)


if __name__=="__main__":unittest.main()
