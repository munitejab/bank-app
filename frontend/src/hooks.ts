import { useEffect, useRef } from 'react';
import { useQuery, useQueryClient } from '@tanstack/react-query';
import { api, type Account, type AppNotification, type Page, type TransferItem, type Txn } from './api';

export const useAccount = () =>
  useQuery({ queryKey: ['account'], queryFn: () => api<Account>('/api/accounts/me') });

export const useTransactions = (accountId: string | undefined, page: number, size: number) =>
  useQuery({
    queryKey: ['transactions', accountId, page, size],
    enabled: !!accountId,
    queryFn: () => api<Page<Txn>>(`/api/accounts/${accountId}/transactions?page=${page}&size=${size}`),
  });

/** NEFT transfers the user has sent that are still waiting for their batch window. */
export const usePendingTransfers = () =>
  useQuery({
    queryKey: ['transfers', 'pending'],
    queryFn: () => api<Page<TransferItem>>('/api/transfers?pendingOnly=true&size=20'),
    refetchInterval: 30_000,
  });

/**
 * Polls the unread count. When it goes UP, something happened (a NEFT settled, a refund, money received),
 * so balances, history and pending transfers are refreshed too without the user doing anything.
 */
export function useUnreadCount() {
  const qc = useQueryClient();
  const query = useQuery({
    queryKey: ['notifications', 'unread'],
    queryFn: () => api<{ count: number }>('/api/notifications/unread-count'),
    refetchInterval: 15_000,
    refetchIntervalInBackground: false,
  });
  const previous = useRef<number | null>(null);
  const count = query.data?.count;
  useEffect(() => {
    if (count === undefined) return;
    if (previous.current !== null && count > previous.current) {
      void qc.invalidateQueries({ queryKey: ['account'] });
      void qc.invalidateQueries({ queryKey: ['transactions'] });
      void qc.invalidateQueries({ queryKey: ['transfers'] });
      void qc.invalidateQueries({ queryKey: ['notifications', 'list'] });
    }
    previous.current = count;
  }, [count, qc]);
  return query;
}

export const useNotifications = (enabled: boolean) =>
  useQuery({
    queryKey: ['notifications', 'list'],
    enabled,
    queryFn: () => api<AppNotification[]>('/api/notifications?size=20'),
  });
