import { createContext } from 'preact';
import { useContext, useRef, useState } from 'preact/hooks';
import { Droplet } from './Droplet.jsx';

// Short notification, hoisted to app root so any view can fire one:
//   toast(text)            neutral (info dot)
//   toast(text, 'good')    green with a check
//   toast(text, 'danger')  red with a cross
// Drawn by the same Droplet as the update/reboot pill, so every notification
// in the panel (and in plugins, via window.sfz.useToast) looks the same.
const ToastContext = createContext(() => {});
const ICON = { good: 'check', danger: 'x', warn: 'dot' };

export function ToastProvider({ children }) {
  const [msg, setMsg] = useState({ text: '', tone: '', n: 0 });
  const [open, setOpen] = useState(false);
  const timer = useRef(null);

  const toast = (text, tone = '') => {
    setMsg((m) => ({ text: String(text || ''), tone, n: m.n + 1 }));
    setOpen(true);
    clearTimeout(timer.current);
    timer.current = setTimeout(() => setOpen(false), 4000);
  };

  return (
    <ToastContext.Provider value={toast}>
      {children}
      <Droplet open={open && !!msg.text} text={msg.text} tone={msg.tone}
               icon={ICON[msg.tone] || 'dot'} nonce={msg.n} />
    </ToastContext.Provider>
  );
}

export const useToast = () => useContext(ToastContext);
