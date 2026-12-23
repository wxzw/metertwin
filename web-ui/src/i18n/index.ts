import zhCN, { type I18nMessages } from './zh-CN';
import enUS from './en-US';
import type { LangCode } from '../types';

const dicts: Record<LangCode, I18nMessages> = {
  'zh-CN': zhCN,
  'en-US': enUS,
};

export function getMessages(lang: LangCode): I18nMessages {
  return dicts[lang] || zhCN;
}

export function fmt(tpl: string, vars: Record<string, string | number>): string {
  return Object.entries(vars).reduce((acc, [k, v]) => acc.replace(`{${k}}`, String(v)), tpl);
}
