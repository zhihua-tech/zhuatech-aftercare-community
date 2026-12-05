"""验证已安装的金蝶 SDK 签名和适配器的 TLS 行为；只连接本进程的回环服务，不接受外部地址。"""
import base64
import hashlib
import hmac
import http.server
import json
from pathlib import Path
import secrets
import ssl
import subprocess
import tempfile
import threading
import unittest
from transport import ContractError, KingdeeReader


class LocalVendorTransport(unittest.TestCase):
    def test_real_sdk_against_local_tls(self):
        with tempfile.TemporaryDirectory() as folder:
            root=Path(folder); cert=root/"cert.pem"; key=root/"key.pem"
            config=root/"tls.cnf"
            config.write_text("[req]\ndistinguished_name=dn\nx509_extensions=extensions\nprompt=no\n"
                              "[dn]\nCN=localhost\n[extensions]\nsubjectAltName=DNS:localhost\n"
                              "basicConstraints=critical,CA:TRUE\n",encoding="ascii")
            subprocess.run(["openssl","req","-new","-newkey","rsa:2048","-nodes","-x509","-days","1",
                            "-config",str(config),"-keyout",str(key),"-out",str(cert)],check=True,
                           stdout=subprocess.DEVNULL,stderr=subprocess.DEVNULL)
            checks=[]; responses=[200,307]; app_id="localtest_"+base64.b64encode(secrets.token_bytes(24)).decode()
            app_secret=secrets.token_hex(24); query={"FormId":"TEST_ONLY","Limit":1}
            class Handler(http.server.BaseHTTPRequestHandler):
                def log_message(self,*args): pass
                def do_POST(self):
                    body=json.loads(self.rfile.read(int(self.headers["Content-Length"])))
                    data="local-account,local-reader,2052,7"
                    expected=base64.b64encode(hmac.new(app_secret.encode(),(app_id+data).encode(),hashlib.sha256)
                                               .hexdigest().encode()).decode()
                    checks.append((self.path=="/K3Cloud"+KingdeeReader.SERVICE,body=={"data":query},
                        self.headers.get("X-Api-ClientID")=="localtest",bool(self.headers.get("X-Api-Signature")),
                        self.headers.get("X-Kd-Appdata")==base64.b64encode(data.encode()).decode(),
                        hmac.compare_digest(self.headers.get("X-Kd-Signature",""),expected)))
                    status=responses.pop(0) if responses else 500
                    self.send_response(status)
                    if status==307:self.send_header("Location","/unexpected")
                    self.end_headers()
                    if status==200:self.wfile.write(b'[[1,"TEST_ONLY"]]')
            server=http.server.HTTPServer(("127.0.0.1",0),Handler)
            ctx=ssl.SSLContext(ssl.PROTOCOL_TLS_SERVER);ctx.load_cert_chain(cert,key)
            server.socket=ctx.wrap_socket(server.socket,server_side=True)
            worker=threading.Thread(target=server.serve_forever,daemon=True);worker.start()
            config={"baseUrl":f"https://localhost:{server.server_port}/K3Cloud","accountId":"local-account",
                    "userName":"local-reader","appId":app_id,"appSecret":app_secret,"orgNumber":"7"}
            try:
                with self.assertRaises(ContractError): KingdeeReader(config)(query)
                self.assertEqual(checks,[])
                reader=KingdeeReader({**config,"caFile":str(cert)})
                self.assertEqual(reader(query),[[1,"TEST_ONLY"]])
                with self.assertRaisesRegex(ContractError,"重定向"): reader(query)
                self.assertEqual(checks,[(True,)*6,(True,)*6])
                self.assertFalse(responses)
            finally:
                server.shutdown();server.server_close();worker.join()


if __name__=="__main__":unittest.main()
