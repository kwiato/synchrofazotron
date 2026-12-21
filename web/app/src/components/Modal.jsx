import { useEffect, useRef } from 'preact/hooks';

// The one modal: dimmed .overlay + .modal card. Closes on a backdrop click and
// on Esc, keeps the page under it from scrolling, and moves focus into the
// dialog (the element marked autofocus, else the first control) and back to
// whatever had it before. Every popup in the panel and in plugins goes through
// here (plugins get it as window.sfz.Modal), so they all behave the same.
// Styles: ui/style.scss (.overlay, .modal).
export function Modal({ open, onClose, title, icon, children }) {
  const boxRef = useRef(null);
  const closeRef = useRef(onClose);
  closeRef.current = onClose;

  useEffect(() => {
    if (!open) return undefined;
    const before = document.activeElement;
    const root = document.documentElement;
    const prevOverflow = root.style.overflow;
    root.style.overflow = 'hidden';
    const onKey = (e) => { if (e.key === 'Escape' && closeRef.current) closeRef.current(); };
    document.addEventListener('keydown', onKey);
    const id = setTimeout(() => {
      const box = boxRef.current;
      if (!box || box.contains(document.activeElement)) return;
      const el = box.querySelector('[autofocus]')
        || box.querySelector('input, select, textarea, button:not([disabled])');
      if (el) el.focus();
    }, 0);
    return () => {
      clearTimeout(id);
      document.removeEventListener('keydown', onKey);
      root.style.overflow = prevOverflow;
      if (before && before.focus) before.focus();
    };
  }, [open]);

  if (!open) return null;
  return (
    <div class="overlay open" onClick={(e) => e.target === e.currentTarget && onClose && onClose()}>
      <div class="modal" ref={boxRef} role="dialog" aria-modal="true" aria-label={title || undefined}>
        {title && <h2>{icon && <i class={'ico ico-' + icon}></i>} {title}</h2>}
        {children}
      </div>
    </div>
  );
}
