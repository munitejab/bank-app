import { useEffect, useRef, useState } from 'react';
import { useMutation, useQueryClient } from '@tanstack/react-query';
import { api } from '../api';
import { useNotifications, useUnreadCount } from '../hooks';
import { formatDate } from '../format';

const ICON: Record<string, string> = {
  NEFT_FAILED: '↩', NEFT_DELAYED: '⏳', NEFT_QUEUED: '⏱', NEFT_SENT: '✓',
  NEFT_RECEIVED: '←', IMPS_SENT: '→', IMPS_RECEIVED: '←',
};
const isBad = (type: string) => type === 'NEFT_FAILED' || type === 'NEFT_DELAYED';

export default function NotificationBell() {
  const [open, setOpen] = useState(false);
  const box = useRef<HTMLDivElement>(null);
  const qc = useQueryClient();
  const unread = useUnreadCount();
  const list = useNotifications(open);
  const count = unread.data?.count ?? 0;

  const refresh = () => {
    void qc.invalidateQueries({ queryKey: ['notifications'] });
  };
  const readAll = useMutation({ mutationFn: () => api('/api/notifications/read-all', { method: 'POST' }), onSuccess: refresh });
  const readOne = useMutation({ mutationFn: (id: string) => api(`/api/notifications/${id}/read`, { method: 'POST' }), onSuccess: refresh });

  useEffect(() => {
    if (!open) return;
    const close = (e: MouseEvent) => { if (!box.current?.contains(e.target as Node)) setOpen(false); };
    document.addEventListener('mousedown', close);
    return () => document.removeEventListener('mousedown', close);
  }, [open]);

  return (
    <div className="bell" ref={box}>
      <button className="ghost bell-btn" onClick={() => setOpen((o) => !o)} aria-label={`Notifications${count ? `, ${count} unread` : ''}`}>
        <span aria-hidden>🔔</span>
        {count > 0 && <span className="bell-badge">{count > 99 ? '99+' : count}</span>}
      </button>
      {open && (
        <div className="bell-panel" role="dialog" aria-label="Notifications">
          <div className="bell-head">
            <strong>Notifications</strong>
            <button className="linklike" disabled={count === 0 || readAll.isPending} onClick={() => readAll.mutate()}>Mark all read</button>
          </div>
          {list.isPending ? <p className="muted pad">Loading…</p>
            : list.isError ? <p className="error pad">Could not load notifications.</p>
            : list.data.length === 0 ? <p className="muted pad">Nothing yet. Transfer updates will show up here.</p>
            : (
              <ul className="bell-list">
                {list.data.map((n) => (
                  <li key={n.id} className={`${n.readAt ? '' : 'unread'} ${isBad(n.type) ? 'bad' : ''}`}
                      onClick={() => { if (!n.readAt) readOne.mutate(n.id); }}>
                    <span className="bell-ico">{ICON[n.type] ?? '•'}</span>
                    <div>
                      <strong>{n.title}</strong>
                      <p>{n.message}</p>
                      <span className="muted small">{formatDate(n.createdAt)}</span>
                    </div>
                  </li>
                ))}
              </ul>
            )}
        </div>
      )}
    </div>
  );
}
