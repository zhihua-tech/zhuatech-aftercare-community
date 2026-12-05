import React, { useState } from "react";
import { Button, Message } from "@alifd/next";
// 上海如静知华信息科技有限公司 https://www.zhuatech.cn/
let sdkPromise;
function loadSdk() {
  if (window.wx?.config) return Promise.resolve(window.wx);
  if (sdkPromise) return sdkPromise;
  sdkPromise = new Promise((resolve, reject) => {
    const script = document.createElement("script");
    script.src = "https://res.wx.qq.com/open/js/jweixin-1.6.0.js";
    script.integrity =
      "sha384-bhnoAf0QbZ3a4P9JqPJNMlBxDP0bxxqnuRLFdwyTOUOUqCcvFKk6Jv4M+x9r+P+d";
    script.crossOrigin = "anonymous";
    script.async = true;
    const fail = () => {
      clearTimeout(timer);
      script.remove();
      sdkPromise = null;
      reject(Error("微信组件加载失败，请检查网络后重试"));
    };
    const timer = setTimeout(fail, 10000);
    script.onload = () => {
      clearTimeout(timer);
      if (window.wx?.config) resolve(window.wx);
      else fail();
    };
    script.onerror = fail;
    document.head.appendChild(script);
  });
  return sdkPromise;
}
function ready(wx, config) {
  return new Promise((resolve, reject) => {
    const timer = setTimeout(
      () => reject(Error("微信授权初始化超时，请重新打开页面")),
      10000,
    );
    wx.config({
      ...config,
      debug: false,
      jsApiList: ["requestMerchantTransfer"],
    });
    wx.ready(() => {
      clearTimeout(timer);
      resolve();
    });
    wx.error(() => {
      clearTimeout(timer);
      reject(Error("微信网页授权失败，请管理员核对安全域名和公众号配置"));
    });
  });
}
function supported(wx) {
  return new Promise((resolve, reject) => {
    const timer = setTimeout(() => reject(Error("微信能力检查超时")), 5000);
    wx.checkJsApi({
      jsApiList: ["requestMerchantTransfer"],
      success: (r) => {
        clearTimeout(timer);
        r.checkResult?.requestMerchantTransfer
          ? resolve()
          : reject(Error("当前微信版本不支持确认收款，请升级微信"));
      },
      fail: () => {
        clearTimeout(timer);
        reject(Error("无法检查微信收款能力"));
      },
    });
  });
}
function invoke(transfer) {
  return new Promise((resolve, reject) => {
    if (!window.WeixinJSBridge?.invoke) {
      reject(Error("微信收款组件未就绪，请在微信内重新打开"));
      return;
    }
    const timer = setTimeout(
      () =>
        reject(
          Error(
            "确认页面暂未返回结果，请关闭弹层后刷新单据核对状态，不要重复申请提现",
          ),
        ),
      120000,
    );
    window.WeixinJSBridge.invoke("requestMerchantTransfer", transfer, (r) => {
      clearTimeout(timer);
      resolve(r?.err_msg || "requestMerchantTransfer:fail");
    });
  });
}
export default function WechatConfirmation({
  item,
  user,
  api,
  refresh,
  onBusy,
}) {
  const [busy, setBusy] = useState(false);
  if (
    item.kind !== "withdrawals" ||
    item.status !== "WAIT_USER_CONFIRM" ||
    user.role !== "ENGINEER" ||
    item.owner !== user.id
  )
    return null;
  const confirm = async () => {
    if (!/MicroMessenger/i.test(navigator.userAgent)) {
      Message.notice("请在微信内打开本系统并登录本人账号，再确认收款。");
      return;
    }
    if (busy) return;
    setBusy(true);
    onBusy?.(true);
    try {
      const data = await api(
        "/withdrawals/" +
          item.id +
          "/confirmation?url=" +
          encodeURIComponent(location.href.split("#")[0]),
      );
      const wx = await loadSdk();
      await ready(wx, data.sdk);
      await supported(wx);
      const result = await invoke(data.transfer);
      if (result === "requestMerchantTransfer:ok")
        Message.notice(
          "微信确认页面已返回，请以本系统查单或通知后的到账状态为准。",
        );
      else if (result === "requestMerchantTransfer:cancel")
        Message.notice("已取消本次确认，未改变提现状态。");
      else Message.error("微信确认页面未能打开，请刷新单据或联系财务核对。");
      await refresh(item.id);
    } catch (e) {
      Message.error(e.message);
    } finally {
      setBusy(false);
      onBusy?.(false);
    }
  };
  return (
    <Button type="primary" loading={busy} onClick={confirm}>
      在微信确认收款
    </Button>
  );
}
