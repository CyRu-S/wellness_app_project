import { useState } from 'react';
import { request } from '../services/api/client';

const EMPTY = { days: [], cursor: null, loading: false, error: null };

function mergeDays(days, posts) {
  const byDate = new Map(days.map(({ date, posts: entries }) => [date, [...entries]]));
  const seen = new Set(days.flatMap((day) => day.posts.map((post) => post.postId)));
  for (const post of posts) {
    if (seen.has(post.postId)) continue;
    if (!byDate.has(post.date)) byDate.set(post.date, []);
    byDate.get(post.date).push(post);
    seen.add(post.postId);
  }
  return [...byDate].map(([date, entries]) => ({ date, posts: entries }));
}

export default function useJournalHistory(journal, path, token) {
  const [page, setPage] = useState(null);
  const current = page && page.journal === journal && page.path === path && page.token === token
    ? page : { ...EMPTY, journal, path, token, days: journal?.history || [], cursor: journal?.historyNextCursor };
  const { cursor, days, loading } = current;

  const loadMore = async () => {
    if (!cursor || loading || !token || !path) return;
    const pending = { ...current, loading: true, error: null };
    setPage(pending);
    try {
      const query = new URLSearchParams({ before: cursor.postedAt, beforeId: String(cursor.id) });
      const result = await request(`${path}?${query}`, { headers: { Authorization: `Bearer ${token}` }, cachePolicy: 'network-only' });
      setPage((active) => active === pending
        ? { ...pending, days: mergeDays(days, result.items), cursor: result.nextCursor, loading: false }
        : active);
    } catch (error) {
      setPage((active) => {
        if (active !== pending) return active;
        const revoked = error.status === 404 || error.status === 403 || error.status === 401;
        return { ...pending, loading: false, error: revoked ? 'Access is no longer available' : 'Could not load older meals',
          ...(revoked ? { days: [], cursor: null } : {}) };
      });
    }
  };
  return { days, hasMore: Boolean(cursor), loading, error: current.error, loadMore };
}
