"""金蝶云星空项目/合同到售后接入事件；不写 ERP，不推断字段或删除。知华科技 https://www.zhuatech.cn/"""
import hashlib
import json
import re
from datetime import date, datetime, timedelta, timezone


class ContractError(ValueError):
    """可直接显示的业务错误，不含客户单据内容或口令。"""


KINDS = ("projects", "contracts")
COMMON = ("id", "organization", "revision", "audit", "status", "title")
FIELDS = {"projects": COMMON + ("customer", "contact"),
          "contracts": COMMON + ("project", "startDate", "endDate", "maxServices", "serviceScope")}
MAX_ROWS = 10000


def require(ok, message):
    if not ok:
        raise ContractError(message)


def encode(value):
    return json.dumps(value, ensure_ascii=False, separators=(",", ":"), sort_keys=True, allow_nan=False).encode("utf-8")


def digest(value):
    return hashlib.sha256(encode(value)).hexdigest()


def positive(value, limit=9223372036854775807):
    require(type(value) in (int, str) and re.fullmatch(r"[1-9][0-9]{0,18}", str(value)),
            "需要无前导零的正整数内码或版本")
    n = int(value)
    require(n <= limit, "整数超出允许范围")
    return n


def text(value, maximum):
    require(isinstance(value, str) and value.strip() and
            len(value.strip().encode("utf-16-le")) // 2 <= maximum, "必填文字缺失或超长")
    return value.strip()


def identifier(value, dotted=False):
    pattern = r"[A-Za-z][A-Za-z0-9_]{0,79}"
    require(isinstance(value, str) and len(value) <= 120 and
            re.fullmatch(pattern + (r"(?:\." + pattern + "){0,2}" if dotted else ""), value),
            "单据或字段标识无效；不能使用表达式")
    return value


def validate_mapping(mapping):
    require(isinstance(mapping, dict) and set(mapping) == {"source", "organization", "forms"}, "映射配置字段不完整")
    require(isinstance(mapping["source"], str) and re.fullmatch(r"[A-Za-z0-9][A-Za-z0-9_.:-]{0,79}", mapping["source"]),
            "接入来源标识无效")
    positive(mapping["organization"])
    forms = mapping["forms"]
    require(isinstance(forms, dict) and set(forms) == set(KINDS), "必须分别映射项目和合同")
    for kind in KINDS:
        form = forms[kind]
        require(isinstance(form, dict) and set(form) == {"formId", "fields", "auditMap", "statusMap", "revisionType"}, "表单映射不完整")
        identifier(form["formId"])
        require(isinstance(form["fields"], dict) and set(form["fields"]) == set(FIELDS[kind]), "缺少或多出业务字段")
        for field in form["fields"].values():
            identifier(field, True)
        require(len(set(form["fields"].values())) == len(form["fields"]), "不同业务字段不可映射到同一列")
        for flag in ("auditMap", "statusMap"):
            states = form[flag]
            require(isinstance(states, dict) and 0 < len(states) <= 40 and
                    all(isinstance(k, str) and 0 < len(k) <= 50 and v in ("ACTIVE", "DISABLED") for k, v in states.items())
                    and "ACTIVE" in states.values(), "审核和启停状态需要显式映射")
        require(form["revisionType"] in ("positiveInteger", "shanghaiTimestamp"), "请指定来源递增版本或上海时间戳")
    require(forms["projects"]["formId"] != forms["contracts"]["formId"], "项目与合同对象不能相同")
    return mapping


def revision(value, mode):
    if mode == "positiveInteger":
        return positive(value)
    require(isinstance(value, str) and re.fullmatch(r"\d{4}-\d\d-\d\d[T ]\d\d:\d\d:\d\d(?:\.\d{1,3})?(?:Z|[+-]\d\d:\d\d)?", value),
            "修改时间缺失、非日期时间或精度高于毫秒")
    try:
        dt = datetime.fromisoformat(value.replace("Z", "+00:00"))
        if dt.tzinfo is None:
            dt = dt.replace(tzinfo=timezone(timedelta(hours=8)))
        elapsed = dt - datetime(1970, 1, 1, tzinfo=timezone.utc)
        return positive(elapsed.days * 86400000 + elapsed.seconds * 1000 + elapsed.microseconds // 1000)
    except (ValueError, OverflowError):
        raise ContractError("修改时间无效") from None


def business_day(value):
    require(isinstance(value, str), "合同日期缺失")
    # 接受业务日期或来源返回的午夜，不截掉时间偏移后猜生效日期。
    m = re.fullmatch(r"(\d{4}-\d\d-\d\d)(?:[T ]00:00:00(?:\.0{1,7})?)?", value)
    require(m, "合同日期必须为业务日期或无时区的午夜")
    try:
        return date.fromisoformat(m.group(1)).isoformat()
    except ValueError:
        raise ContractError("合同日期无效") from None


def event(kind, row, mapping):
    require(isinstance(row, list) and len(row) == len(FIELDS[kind]), "返回列数与映射不符")
    data = dict(zip(FIELDS[kind], row))
    require(positive(data["organization"]) == positive(mapping["organization"]), "返回行不属于指定采购/服务组织")
    form = mapping["forms"][kind]
    flags = []
    for key in ("audit", "status"):
        value = data[key]
        require(isinstance(value, str) and value in form[key+"Map"], "来源审核或启停状态没有映射，禁止默认生效")
        flags.append(form[key+"Map"][value])
    fields = {"title": text(data["title"], 200), "status": "ACTIVE" if flags == ["ACTIVE", "ACTIVE"] else "DISABLED"}
    if kind == "projects":
        fields.update(customer=text(data["customer"], 200), contact=text(data["contact"], 200))
    else:
        fields.update(externalProjectId="P:"+str(positive(data["project"])), startDate=business_day(data["startDate"]),
                      endDate=business_day(data["endDate"]), maxServices=positive(data["maxServices"], 1000000),
                      serviceScope=text(data["serviceScope"],1000))
        require(fields["startDate"] <= fields["endDate"], "合同结束日期早于生效日期")
    return {"kind": kind, "externalId": ("P:" if kind == "projects" else "C:")+str(positive(data["id"])),
            "revision": revision(data["revision"], form["revisionType"]), "operation": "UPSERT", "data": fields}


def query(mapping, kind, after, limit):
    f = mapping["forms"][kind]
    fields = f["fields"]
    return {"FormId": f["formId"], "FieldKeys": ",".join(fields[name] for name in FIELDS[kind]),
            "FilterString": f"{fields['organization']}={positive(mapping['organization'])} AND {fields['id']}>{int(after)}",
            "OrderString": fields["id"] + " ASC", "StartRow": 0, "Limit": limit, "TopRowCount": 0}


def extract(mapping, read_page, page_size=60):
    validate_mapping(mapping)
    require(type(page_size) is int and 1 <= page_size <= 100, "每次查询1–100行")
    pages = {k: [] for k in KINDS}
    for kind in KINDS:
        after = 0
        while True:
            rows = read_page(query(mapping,kind,after,page_size))
            require(isinstance(rows,list) and len(rows) <= page_size, "查询未返回有效分页数组")
            for row in rows:
                require(isinstance(row,list) and row and positive(row[0]) > after, "分页内码未严格递增，停止以免漏单")
                after = positive(row[0])
                require(sum(map(len,pages.values())) < MAX_ROWS, "单次提取超过一万行，请重新确认客户范围")
                pages[kind].append(row)
            if not rows:
                break
            # 即使服务端自行降低每页条数，仍按最后一条内码继续，直到空页。
    collect(mapping,pages)
    return pages


def collect(mapping, rows):
    validate_mapping(mapping)
    require(isinstance(rows,dict) and set(rows) == set(KINDS) and all(isinstance(rows[k],list) for k in KINDS)
            and sum(map(len,rows.values())) <= MAX_ROWS, "提取文件结构或数量无效")
    events, projects = [], {}
    for kind in KINDS:
        after=0
        for index,row in enumerate(rows[kind],1):
            try:
                entry = event(kind,row,mapping)
                key = positive(row[0])
                require(key>after,"内码重复或顺序不正确")
                after=key
                if kind=="projects":
                    projects[entry["externalId"]]=entry["data"]["status"]
                else:
                    require(entry["data"]["externalProjectId"] in projects,"本次同组织项目中找不到合同的项目")
                    require(entry["data"]["status"]!="ACTIVE" or projects[entry["data"]["externalProjectId"]]=="ACTIVE",
                            "所属项目已停用但合同仍标为生效，请核对源单状态")
                events.append(entry)
            except ContractError as ex:
                raise ContractError(f"{kind} 第 {index} 行：{ex}") from None
    return events


def batches(mapping, events):
    group=[]
    def package(items):
        return {"source":mapping["source"],"batchId":"k3-"+digest([mapping["source"], mapping["organization"],items]),"events":items}
    for item in events:
        candidate=group+[item]
        if group and (item["kind"]!=group[0]["kind"] or len(candidate)>100 or len(encode(package(candidate)))>180000):
            yield package(group)
            group=[]
        group.append(item)
    if group:
        yield package(group)
