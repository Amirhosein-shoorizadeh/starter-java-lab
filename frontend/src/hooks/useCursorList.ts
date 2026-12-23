// Cursor pagination for long lists (GEN-09). React 18+ & TypeScript.
import { useCallback, useEffect, useRef, useState } from 'react';

export type CursorPage<T> = { items: T[]; next_cursor: string | null };

export function useCursorList<T>(url: string, limit = 50, token?: string) {
  const [items, setItems] = useState<T[]>([]);
  const [cursor, setCursor] = useState<string | null>(null);
  const [hasMore, setHasMore] = useState(true);
  const [loading, setLoading] = useState(false);
  const [error, setError] = useState<string | null>(null);
  const inFlight = useRef(false);

  const fetchPage = useCallback(async (after: string | null, reset: boolean) => {
    if (inFlight.current) return;
    inFlight.current = true;
    setLoading(true);
    setError(null);
    try {
      const q = new URLSearchParams({ limit: String(limit) });
      if (after) q.set('cursor', after);
      const sep = url.includes('?') ? '&' : '?';
      const res = await fetch(`${url}${sep}${q}`, {
        headers: token ? { Authorization: `Bearer ${token}` } : undefined,
      });
      if (!res.ok) {
        const problem = await res.json().catch(() => null);
        throw new Error(problem?.detail ?? `HTTP ${res.status}`);
      }
      const page = (await res.json()) as CursorPage<T>;
      setItems((prev) => (reset ? page.items : [...prev, ...page.items]));
      setCursor(page.next_cursor);
      setHasMore(Boolean(page.next_cursor));
    } catch (e) {
      setError((e as Error).message);
    } finally {
      inFlight.current = false;
      setLoading(false);
    }
  }, [url, limit, token]);

  useEffect(() => {
    const timerId = window.setTimeout(() => {
      void fetchPage(null, true);
    }, 0);
    return () => window.clearTimeout(timerId);
  }, [fetchPage]);

  const loadMore = useCallback(() => {
    if (hasMore && cursor) void fetchPage(cursor, false);
  }, [hasMore, cursor, fetchPage]);

  const reload = useCallback(() => {
    setItems([]);
    setCursor(null);
    setHasMore(true);
    void fetchPage(null, true);
  }, [fetchPage]);

  return { items, loadMore, reload, hasMore, loading, error };
}
