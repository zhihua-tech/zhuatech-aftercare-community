"""只读金蝶接口与售后签名批次客户端；两端连接、证书及身份互不复用。知华科技 https://www.zhuatech.cn/"""
import hashlib
import hmac
import http.cookiejar
import json
import os
import re
import ssl
import stat
import tempfile
import time
import urllib.error
import urllib.parse
import urllib.request
from pathlib import Path
from bridge import ContractError, encode, require


def decode(raw):
    def unique(pairs):
        obj={}
        for k,v in pairs:
            require(k not in obj,"JSON 含重复字段")
            obj[k]=v
        return obj
    def invalid(_):
        raise ContractError("JSON 含非有限数")
    try:
        return json.loads(raw.decode("utf-8"),object_pairs_hook=unique,parse_constant=invalid)
    except (UnicodeError,json.JSONDecodeError,RecursionError):
        raise ContractError("无效的 UTF-8 JSON 文件或回复") from None


def read_file(path, maximum, private=True):
    fd=os.open(path, os.O_RDONLY | getattr(os,"O_NOFOLLOW",0) | getattr(os,"O_NONBLOCK",0))
    with os.fdopen(fd,"rb") as f:
        meta=os.fstat(f.fileno())
        require(stat.S_ISREG(meta.st_mode) and meta.st_size<=maximum,"文件不是普通文件或已超过大小限制")
        require(not private or not (meta.st_mode & 0o077),"业务快照及密钥文件须仅当前账号可读（0600 或 0400）")
        raw=f.read(maximum+1)
        require(len(raw)<=maximum,"文件超出大小限制")
        return decode(raw)


def save_new(path, data):
    dest=Path(path)
    raw=encode(data)
    require(len(raw)<=32*1024*1024,"提取快照超过32 MiB，请重新确认范围")
    # 同文件系统原子发布；已有快照绝不覆盖，失败不留下可误用的半份文件。
    fd,temp=tempfile.mkstemp(prefix=".extract-",dir=dest.parent)
    try:
        with os.fdopen(fd,"wb") as out:
            out.write(raw);out.flush();os.fsync(out.fileno())
        os.link(temp,dest)
    finally:
        os.unlink(temp)


def base_url(value,local=False):
    require(isinstance(value,str) and len(value)<2048,"接口地址无效")
    url=urllib.parse.urlsplit(value)
    require(url.hostname and not url.username and not url.password and not url.query and not url.fragment
            and not any(ord(c)<=32 or c=="\\" for c in value),"接口地址不能含账号、参数或片段")
    require(url.scheme=="https" or local and url.scheme=="http" and url.hostname in ("127.0.0.1","::1"),
            "接口必须用 HTTPS；仅售后本机回环测试可用 HTTP")
    require(not any(p in (".","..") for p in urllib.parse.unquote(url.path).split("/")),"接口地址路径无效")
    return value.rstrip("/")


class NoRedirect(urllib.request.HTTPRedirectHandler):
    def redirect_request(self,*args,**kwargs):
        raise ContractError("对端返回重定向，已停止，未向其他地址转发签名")


class Transport:
    def __init__(self,ca=None):
        self.cookies=http.cookiejar.CookieJar()
        self.opener=urllib.request.build_opener(urllib.request.ProxyHandler({}),NoRedirect(),
                urllib.request.HTTPSHandler(context=ssl.create_default_context(cafile=ca)),
                urllib.request.HTTPCookieProcessor(self.cookies))

    def post(self,url,raw,headers,limit):
        request=urllib.request.Request(url,data=raw,method="POST",headers={**headers,"Content-Type":"application/json; charset=utf-8"})
        try:
            with self.opener.open(request,timeout=20) as reply:
                require(reply.status in (200,202),"对端未确认请求")
                buff=reply.read(limit+1)
                require(len(buff)<=limit,"回复超出限定大小")
                return decode(buff)
        except urllib.error.HTTPError as ex:
            code=ex.code
            ex.close()
            raise ContractError(f"对端 HTTP {code}，请核对权限、证书或接入配置；未输出报文") from None
        except (TimeoutError,urllib.error.URLError,OSError):
            raise ContractError("连接超时或证书校验失败；先核对接入任务，不能假定未收到") from None


class KingdeeReader:
    """SDK 3.0.0 提供金蝶签名；旧 SDK 自带的未校验证书传输不在此调用路径。"""
    SERVICE="/Kingdee.BOS.WebApi.ServicesStub.DynamicFormService.ExecuteBillQuery.common.kdsvc"
    def __init__(self,config):
        required={"baseUrl","accountId","userName","appId","appSecret","orgNumber"}
        require(isinstance(config,dict) and required<=set(config)<=required|{"caFile"}
                and all(isinstance(config[k],str) and config[k].strip() for k in required-{"orgNumber"}),"金蝶独立只读凭据配置不完整")
        organization=config["orgNumber"]
        require(type(organization) in (int,str) and re.fullmatch(r"[1-9][0-9]{0,9}",str(organization))
                and int(organization)<=2147483647,"SDK 授权组织号必须为明确的正整数，不能使用默认组织")
        url=base_url(config["baseUrl"])
        try:
            from k3cloud_webapi_sdk.main import K3CloudApiSdk
        except ImportError:
            raise ContractError("请在独立虚拟环境安装客户版本对应的金蝶官方 SDK；主系统启动不依赖它") from None
        self.url=url+self.SERVICE
        self.net=Transport(config.get("caFile"))
        try:
            self.sdk=K3CloudApiSdk()
            self.sdk.InitConfig(config["accountId"],config["userName"],config["appId"],config["appSecret"],
                                server_url=url+"/",lcid=2052,org_num=int(organization))
            require(callable(getattr(self.sdk,"BuildHeader",None)),"SDK 不提供受支持的签名方法")
        except Exception:
            raise ContractError("金蝶 SDK 初始化失败，请核对版本和私有配置") from None

    def __call__(self,data):
        try:
            headers=self.sdk.BuildHeader(self.url)
            require(isinstance(headers,dict) and all(isinstance(headers.get(k),str) and headers[k].strip()
                        for k in ("X-Api-ClientID","X-Api-Signature","X-Kd-Appdata","X-Kd-Signature")),
                    "SDK 未生成完整签名，未发送查询")
        except Exception:
            raise ContractError("金蝶 SDK 签名失败；未输出签发信息") from None
        result=self.net.post(self.url,encode({"data":data}),headers,4*1024*1024)
        require(isinstance(result,list) and all(isinstance(row,list) for row in result),
                "金蝶未返回预期的查询行；请核对表单、字段及数据权限")
        return result


class Receiver:
    PATH="/api/integrations/jobs"
    def __init__(self,config,source):
        require(isinstance(config,dict) and {"baseUrl","source","secret"}<=set(config)<={"baseUrl","source","secret","caFile"}
                and source==config["source"] and isinstance(config["secret"],str) and 32<=len(config["secret"])<=256,
                "接收端来源与映射不符或来源密钥无效")
        self.url=base_url(config["baseUrl"],True)+self.PATH
        self.secret=config["secret"].encode("utf-8")
        self.net=Transport(config.get("caFile"))

    def send(self,batch):
        raw=encode(batch); ts=str(int(time.time()))
        message="\n".join(["v1","POST",self.PATH,batch["source"],ts,hashlib.sha256(raw).hexdigest()])
        signature=hmac.new(self.secret,message.encode("utf-8"),hashlib.sha256).hexdigest()
        res=self.net.post(self.url,raw,{"X-Timestamp":ts,"X-Signature":signature},256*1024)
        matched=isinstance(res,dict) and res.get("source")==batch["source"] and res.get("request_key")==batch["batchId"]
        require(matched,"接收方回执与原来源或批次号不符，请在接入任务中核对")
        require(res.get("status")=="SUCCEEDED","接收方未确认业务成功，请查询原批次；未继续后续批次")
        details=res.get("result")
        receipts=details.get("results") if isinstance(details,dict) else None
        require(isinstance(receipts,list) and len(receipts)==len(batch["events"]),"逐行回执不完整")
        for event,line in zip(batch["events"],receipts):
            require(isinstance(line,dict) and line.get("externalId")==event["externalId"]
                    and isinstance(line.get("id"),str) and re.fullmatch(r"[A-Za-z0-9_-]{1,36}",line["id"])
                    and type(line.get("duplicate")) is bool,"回执行顺序、原单编号或处理标志不完整，停止同步")
