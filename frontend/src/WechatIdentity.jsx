import React, { useEffect, useRef, useState } from "react";
import { Button, Dialog, Input, Message, Form } from "@alifd/next";
// 上海如静知华信息科技有限公司 https://www.zhuatech.cn/
export function WechatBindingReturn({ api }) {
  const started = useRef(false);
  useEffect(() => {
    const query = new URLSearchParams(location.search);
    if (query.get("wechat_binding") !== "1" || started.current) return;
    started.current = true;
    const code = query.get("code") || "",
      state = query.get("state") || "";
    // 授权码不留在地址栏、复制链接或后续 Referrer 中。
    history.replaceState(null, "", location.pathname + "#profile");
    window.dispatchEvent(new HashChangeEvent("hashchange"));
    if (!code || !state) {
      Message.error("微信未返回授权结果，请在个人信息重新绑定");
      return;
    }
    api("/profile/wechat/finish", { code, state })
      .then(() => {
        Message.success("本人微信收款账号已绑定");
        window.dispatchEvent(new Event("wechat-bound"));
      })
      .catch((e) => Message.error(e.message));
  }, [api]);
  return null;
}
export function WechatIdentityPanel({ api }) {
  const [info, setInfo] = useState(null),
    [error, setError] = useState(""),
    [revision, setRevision] = useState(0);
  const [open, setOpen] = useState(false),
    [password, setPassword] = useState(""),
    [busy, setBusy] = useState(false),
    [failure, setFailure] = useState("");
  useEffect(() => {
    let active = true;
    setError("");
    api("/profile/wechat")
      .then((r) => active && setInfo(r))
      .catch((e) => active && setError(e.message));
    return () => {
      active = false;
    };
  }, [api, revision]);
  useEffect(() => {
    const update = () => setRevision((v) => v + 1);
    window.addEventListener("wechat-bound", update);
    return () => window.removeEventListener("wechat-bound", update);
  }, []);
  const start = async () => {
    if (busy) return;
    if (!password) {
      setFailure("请输入当前登录密码");
      return;
    }
    setBusy(true);
    setFailure("");
    try {
      const result = await api("/profile/wechat/start", { password });
      const url = new URL(result.authorizationUrl);
      if (
        url.origin !== "https://open.weixin.qq.com" ||
        url.pathname !== "/connect/oauth2/authorize"
      )
        throw Error("授权地址无效");
      location.assign(url.href);
    } catch (e) {
      setFailure(e.message);
      setBusy(false);
      setPassword("");
    }
  };
  return (
    <section className="detail-section">
      <h2>微信收款账号</h2>
      {error ? (
        <Message type="error">
          {error}{" "}
          <Button text onClick={() => setRevision((v) => v + 1)}>
            重试
          </Button>
        </Message>
      ) : !info ? (
        <p>正在读取绑定状态…</p>
      ) : (
        <>
          <dl className="settings-grid">
            <dt>绑定状态</dt>
            <dd>
              {info.bound
                ? "已绑定"
                : info.enabled
                  ? "尚未绑定"
                  : "管理员尚未启用"}
            </dd>
            {info.bound && (
              <>
                <dt>收款账号</dt>
                <dd>{info.maskedOpenid}</dd>
                <dt>公众号 AppID</dt>
                <dd>{info.appId}</dd>
                <dt>绑定时间</dt>
                <dd>
                  {new Date(info.boundAt).toLocaleString("zh-CN", {
                    timeZone: "Asia/Shanghai",
                    hour12: false,
                  })}
                </dd>
              </>
            )}
          </dl>
          <Message type="notice" shape="inline">
            绑定仅确认当前微信身份，不等同于身份证实名核验。新提现自动使用绑定账号，不能在申请中替换收款人。变更绑定需先由管理员核实身份及未结款项，当前不开放自行换绑。
          </Message>
          {!info.bound && info.enabled && (
            <Button
              type="primary"
              onClick={() => {
                if (!/MicroMessenger/i.test(navigator.userAgent)) {
                  Message.notice("请在微信内打开本系统，登录本人账号后绑定");
                  return;
                }
                setPassword("");
                setFailure("");
                setOpen(true);
              }}
            >
              绑定本人微信
            </Button>
          )}
        </>
      )}
      {open && (
        <Dialog
          visible
          className="editor"
          title="绑定本人微信收款账号"
          closeMode={busy ? [] : ["close", "esc", "mask"]}
          onClose={() => !busy && setOpen(false)}
          footer={
            <>
              <Button disabled={busy} onClick={() => setOpen(false)}>
                取消
              </Button>
              <Button type="primary" loading={busy} onClick={start}>
                验证并前往微信
              </Button>
            </>
          }
        >
          <p>
            请确认正在使用您本人的微信。验证登录密码后，将跳转微信网页授权。
          </p>
          {failure && <Message type="error">{failure}</Message>}
          <Form
            component="form"
            field={false}
            labelAlign="top"
            onSubmit={(event) => {
              event.preventDefault();
              start();
            }}
          >
            <Form.Item label="当前登录密码" asterisk>
              <Input.Password
                aria-label="绑定验证登录密码"
                autoComplete="current-password"
                value={password}
                maxLength={64}
                disabled={busy}
                onChange={setPassword}
              />
            </Form.Item>
          </Form>
        </Dialog>
      )}
    </section>
  );
}
export function WechatRecipient({ api, value, onChange, id, label }) {
  const [info, setInfo] = useState(null),
    [error, setError] = useState(""),
    [revision, setRevision] = useState(0);
  useEffect(() => {
    let active = true;
    setError("");
    api("/profile/wechat")
      .then((r) => {
        if (!active) return;
        setInfo(r);
        if (r.enabled) onChange(r.bound ? "WECHAT_BOUND" : "");
      })
      .catch((e) => active && setError(e.message));
    return () => {
      active = false;
    };
  }, [api, revision]);
  if (error)
    return (
      <Message type="error">
        {error}{" "}
        <Button text onClick={() => setRevision((v) => v + 1)}>
          重试
        </Button>
      </Message>
    );
  if (!info) return <span>正在核对收款账号…</span>;
  if (info.enabled)
    return info.bound ? (
      <span>本人已绑定微信：{info.maskedOpenid}（申请时由服务端固定）</span>
    ) : (
      <Message type="warning">
        请取消本次申请，在“个人信息”完成微信绑定后再申请。
      </Message>
    );
  return (
    <>
      <Input
        id={id}
        aria-label={label}
        value={value}
        onChange={onChange}
        maxLength={150}
      />
      <p className="muted">
        当前未启用微信绑定；手填标识仅供本地业务流程验证，不能发起真实付款。
      </p>
    </>
  );
}
