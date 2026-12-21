// Confirmation dialogs in the panel's own look instead of window.confirm()
// (which on Android shows the device address as the title and the system's
// buttons). A plain function, not a hook, so non-component code such as
// doReboot can await it too; <ConfirmHost/> in the Shell renders the dialog.
//   if (!(await askConfirm({ title, text, ok, danger: true }))) return;
import { useEffect, useReducer } from 'preact/hooks';

let current = null;      // {title, text, ok, cancel, icon, danger, resolve}
const subs = new Set();
const notify = () => subs.forEach((f) => f());

export function askConfirm(opts) {
  if (current) current.resolve(false);           // a newer question wins
  return new Promise((resolve) => {
    current = { ...(typeof opts === 'string' ? { title: opts } : opts), resolve };
    notify();
  });
}

export function answer(yes) {
  if (!current) return;
  const { resolve } = current;
  current = null;
  notify();
  resolve(!!yes);
}

export function useConfirmState() {
  const [, bump] = useReducer((n) => n + 1, 0);
  useEffect(() => { subs.add(bump); return () => subs.delete(bump); }, []);
  return current;
}
