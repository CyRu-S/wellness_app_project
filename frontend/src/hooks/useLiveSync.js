import { useEffect } from 'react';
import { AppState } from 'react-native';
import { useDispatch, useSelector } from 'react-redux';
import { loadNotifications } from '../store/slices/notificationSlice';
import { request, refreshPageResponses } from '../services/api/client';
import { subscribeLiveUpdates } from '../services/api/liveUpdates';
import { expireSession, validateRestoredSession } from '../store/slices/authSlice';
import { tagsOverlap } from '../services/api/cacheTags';

// Presence needs a small heartbeat. Page data and badges use change signals,
// never repeated GETs while nothing has changed.
export default function useLiveSync() {
  const dispatch = useDispatch();
  const token = useSelector((state) => state.auth.token);
  useEffect(() => {
    if (!token) return undefined;
    let stopped = false;
    let busy = false;
    let unsubscribe = null;
    const dayFormatter = new Intl.DateTimeFormat('en-CA', { timeZone: 'Asia/Kolkata' });
    let lastDay = dayFormatter.format(new Date());
    const active = () => (!AppState.currentState || AppState.currentState === 'active')
      && (typeof document === 'undefined' || !document.hidden);
    const notifications = (tags = null) => {
      if (stopped || !active()) return;
      if (!tagsOverlap(tags, ['notifications'])) return;
      refreshPageResponses(['/notifications']);
      dispatch(loadNotifications());
    };
    const connect = () => {
      unsubscribe?.(); unsubscribe = null;
      if (!stopped && active()) unsubscribe = subscribeLiveUpdates(token, (tags, status) => {
        if ([401, 403].includes(status)) { dispatch(expireSession()); return; }
        if (!tags) dispatch(validateRestoredSession());
        notifications(tags);
      });
    };
    const heartbeat = async () => {
      if (stopped || busy || (AppState.currentState && AppState.currentState !== 'active')
        || (typeof document !== 'undefined' && document.hidden)) return;
      const today = dayFormatter.format(new Date());
      if (today !== lastDay) { lastDay = today; notifications(); }
      busy = true;
      try { await request('/presence', { method: 'POST', headers: { Authorization: `Bearer ${token}` } }); }
      catch { /* The next foreground heartbeat retries after an outage. */ }
      finally { busy = false; }
    };
    dispatch(validateRestoredSession());
    notifications(); connect();
    heartbeat();
    const timer = setInterval(heartbeat, 45000);
    const foreground = () => {
      connect();
      if (active()) { dispatch(validateRestoredSession()); notifications(); heartbeat(); }
    };
    const subscription = AppState.addEventListener('change', foreground);
    if (typeof document !== 'undefined') document.addEventListener('visibilitychange', foreground);
    return () => {
      stopped = true; unsubscribe?.(); clearInterval(timer); subscription.remove();
      if (typeof document !== 'undefined') document.removeEventListener('visibilitychange', foreground);
    };
  }, [dispatch, token]);
}
