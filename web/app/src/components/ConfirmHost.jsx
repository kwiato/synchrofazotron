import { useI18n } from '../i18n.jsx';
import { answer, useConfirmState } from '../confirm.js';
import { Modal } from './Modal.jsx';

// Renders the pending askConfirm() question (see confirm.js). The confirm
// button is focused first; `danger` paints it red for destructive actions.
export function ConfirmHost() {
  const { t } = useI18n();
  const q = useConfirmState();
  return (
    <Modal open={!!q} onClose={() => answer(false)} title={q && q.title} icon={q && q.icon}>
      {q && q.text && <p class={q.title ? 'muted' : ''}>{q.text}</p>}
      {q && (
        <>
          <button class={'btn' + (q.danger ? ' danger' : '')} autofocus onClick={() => answer(true)}>
            {q.ok || t('modal_ok')}
          </button>
          <button class="btn sec" onClick={() => answer(false)}>{q.cancel || t('modal_cancel')}</button>
        </>
      )}
    </Modal>
  );
}
