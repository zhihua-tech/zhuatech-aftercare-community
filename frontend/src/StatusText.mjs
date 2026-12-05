// 上海如静知华信息科技有限公司 https://www.zhuatech.cn/
// 商业授权或定制开发请微信添加微信号zhuatech或zhuatech2进行咨询。
import React from 'react';
import { labels } from './catalog.js';

const tones = {
  success: ['ACTIVE', 'CLOSED', 'CONFIRMED', 'PAID', 'APPROVED', 'COMPLETE', 'SUCCEEDED', 'DONE', 'AUTHENTIC', 'VERIFIED_INTERNAL'],
  processing: ['ASSIGNED', 'ACCEPTED', 'IN_PROGRESS', 'SHIPPED', 'RUNNING', 'PAYMENT_PENDING'],
  warning: ['NEW', 'PENDING', 'REQUESTED', 'SUBMITTED', 'PENDING_REVIEW', 'WAITING_PARTS', 'WAIT_RECEIPT', 'DISPUTED', 'WAIVER_PENDING', 'APPROVED_NOT_CONFIGURED', 'PAYMENT_UNKNOWN', 'WAIT_USER_CONFIRM', 'CORRECTION_REVIEW', 'CORRECTION_CONFIRM', 'EXPIRED', 'STALE', 'INCONCLUSIVE'],
  error: ['FAILED', 'PAYMENT_FAILED', 'INVALID', 'NOT_AUTHENTIC', 'INTERRUPTED', 'REJECTED','NEEDS_CHECK','REISSUE_REQUIRED','UNTRUSTED_SIGNER'],
};

/** 只读业务状态：颜色辅助识别，文字始终保留；未知状态不暗示成功。 */
export function statusTone(value) {
  return Object.entries(tones).find(([, values]) => values.includes(value))?.[0] || 'neutral';
}

/** 不接受交互属性，避免状态被读屏和键盘当成操作按钮。 */
export default function StatusText({ value, label }) {
  const text = label || labels[value] || value || '—';
  return React.createElement('span', { className: `record-status record-status--${statusTone(value)}` },
    React.createElement('span', { className: 'record-status-dot', 'aria-hidden': true }),
    React.createElement('span', { className: 'record-status-label' }, text));
}
