import { useCallback, useRef, useState } from 'react';
import { AppState } from 'react-native';
import Alert from '../utils/appAlert';
import { useFocusEffect, useRoute } from '@react-navigation/native';
import { useDispatch, useSelector } from 'react-redux';
import { refreshPageResponses } from '../services/api/client';
import { subscribeLiveUpdates } from '../services/api/liveUpdates';
import { responseTags, tagsOverlap } from '../services/api/cacheTags';
import { loadAdminMembers, loadAdminAttention, loadAdminDirectory, loadAdminApprovals, loadAdminMemberPlan, loadAdminProducts } from '../store/slices/adminSlice';
import { refreshDashboard } from '../store/slices/dashboardSlice';
import { loadMeals } from '../store/slices/mealSlice';
import { loadPlan } from '../store/slices/planSlice';
import { loadActivities } from '../store/slices/activitySlice';
import { loadProfile } from '../store/slices/profileSlice';
import { loadNotifications, loadNotificationPreferences } from '../store/slices/notificationSlice';
import { loadSharedMembers, loadSharedMemberToday, loadAdminMemberAccess } from '../store/slices/memberAccessSlice';
import { loadAdminMemberJournal } from '../store/slices/adminMemberJournalSlice';
import { loadLeaderboard } from '../store/slices/leaderboardSlice';

const LIVE_SYNC_PAGES = new Set(['AdminDashboard', 'Reports', 'Alerts', 'Dashboard', 'TodayTimeline', 'DailyPlan', 'UserDetails', 'SharedMembers', 'SharedMemberToday', 'Leaderboard']);

export default function usePageRefresh() {
  const route = useRoute();
  const dispatch = useDispatch();
  const token = useSelector((state) => state.auth.token);
  const busy = useRef(null);
  const rerun = useRef(null);
  const [refreshing, setRefreshing] = useState(false);
  const name = route.name;
  const memberId = route.params?.memberId ?? route.params?.id;
  const config = useCallback((force = false) => {
    const read = (paths, action) => ({ paths, action });
    const dashboard = () => read(['/dashboard'], refreshDashboard());
    const meals = () => read(['/meals/today', '/plans/today', '/meal-posts/timeline', '/meal-posts'], loadMeals());
    const plan = () => read(['/plans/today'], loadPlan());
    const leaderboard = () => read(['/leaderboard'], loadLeaderboard({ force }));
    if (['AdminDashboard', 'Reports', 'DietPlans'].includes(name))
      return [read(['/admin/workspace', '/admin/members', '/admin/approvals'], loadAdminMembers({ force }))];
    if (name === 'Products') return [read(['/admin/products'], loadAdminProducts())];
    if (name === 'Alerts') return [read(['/admin/attention'], loadAdminAttention())];
    if (name === 'UserList') return [read(['/admin/members'], loadAdminDirectory())];
    if (name === 'UserRequests') return [read(['/admin/approvals'], loadAdminApprovals())];
    if (name === 'Dashboard') return [dashboard(), meals(), plan(), leaderboard()];
    if (name === 'Leaderboard') return [leaderboard()];
    if (['TodayTimeline', 'MealDetails'].includes(name)) return [meals(), plan()];
    if (name === 'ActivityTimer' || name === 'Move') return [read(['/activities'], loadActivities())];
    if (name === 'DailyPlan') return [plan()];
    if (['Notifications', 'AdminNotifications'].includes(name)) return [read(['/notifications'], loadNotifications())];
    if (['NotificationSettings', 'HealthPreferences'].includes(name)) return [read(['/notifications/preferences'], loadNotificationPreferences()), read(['/profile'], loadProfile(token))];
    if (['ProfileHome', 'AdminProfile', 'EditProfile', 'BodyDetails', 'PrivacyData'].includes(name)) return [read(['/profile'], loadProfile(token))];
    if (['MemberAccess', 'ManageMemberAccess'].includes(name)) return [read(['/admin/member-access'], loadAdminMemberAccess())];
    if (name === 'SharedMembers') return [read(['/shared-members'], loadSharedMembers())];
    if (name === 'SharedMemberToday') return [read([`/shared-members/${memberId}/today`, `/shared-members/${memberId}/journal?historyLimit=20`, `/shared-members/${memberId}/attention`], loadSharedMemberToday(memberId))];
    if (name === 'UserDetails') return [read([`/admin/users/${memberId}/journal?historyLimit=20`], loadAdminMemberJournal({ memberId })),
      read([`/admin/plans/members/${memberId}`], loadAdminMemberPlan(memberId)), read(['/admin/members'], loadAdminDirectory())];
    return null;
  }, [name, memberId, token]);
  const load = useCallback(async function refreshPage(force = false, tags = null) {
    if (!token || (AppState.currentState && AppState.currentState !== 'active')
      || (typeof document !== 'undefined' && document.hidden)) return;
    if (busy.current) {
      if (!force) {
        rerun.current = !tags || rerun.current === true ? true : [...new Set([...(rerun.current || []), ...tags])];
        return;
      }
      // A real pull must wait for the current load and then fetch fresh data;
      // previously it silently did nothing while focus/live loading was busy.
      setRefreshing(true);
      await busy.current;
      return refreshPage(true);
    }
    const reads = config(force)?.filter((read) => read.paths.some((path) => tagsOverlap(tags, responseTags(path))));
    if (!reads?.length) return;
    // Opening a page and pulling to refresh both read current server data.
    refreshPageResponses([...new Set(reads.flatMap((read) => read.paths).filter((path) => tagsOverlap(tags, responseTags(path))))]);
    if (force) setRefreshing(true);
    const operation = (async () => {
      const results = await Promise.all(reads.map(async ({ action }) => {
        let result = await dispatch(action);
        // Wait for an existing read/write before forcing a new read of this page.
        const started = Date.now();
        while (force && result.meta?.condition && Date.now() - started < 20000) {
          await new Promise((resolve) => setTimeout(resolve, 100));
          result = await dispatch(action);
        }
        return result;
      }));
      const rejected = results.filter((result) => result.meta?.requestStatus === 'rejected');
      const failed = rejected.find((result) => !result.meta?.condition) || rejected[0];
      if (force && failed) {
        if (failed.meta?.condition) Alert.alert('Refresh pending', 'Updates are still syncing. Please try again shortly.');
        else Alert.alert('Refresh failed', failed.payload?.message || failed.error?.message || 'Please try again.');
      }
    })();
    busy.current = operation;
    try { await operation; }
    finally {
      busy.current = null;
      if (force) setRefreshing(false);
      if (rerun.current) { const queued = rerun.current; rerun.current = null; refreshPage(false, queued === true ? null : queued); }
    }
  }, [token, config, dispatch]);
  useFocusEffect(useCallback(() => {
    load();
    let stopped = false, unsubscribe = null;
    const active = () => (!AppState.currentState || AppState.currentState === 'active')
      && (typeof document === 'undefined' || !document.hidden);
    const syncConnection = () => {
      unsubscribe?.(); unsubscribe = null;
      if (!stopped && active()) {
        if (LIVE_SYNC_PAGES.has(name)) unsubscribe = subscribeLiveUpdates(token, (tags) => load(false, tags));
        load();
      }
    };
    if (LIVE_SYNC_PAGES.has(name) && active()) unsubscribe = subscribeLiveUpdates(token, (tags) => load(false, tags));
    const subscription = AppState.addEventListener?.('change', syncConnection);
    if (typeof document !== 'undefined') document.addEventListener('visibilitychange', syncConnection);
    return () => {
      stopped = true; rerun.current = null;
      unsubscribe?.();
      subscription?.remove();
      if (typeof document !== 'undefined') document.removeEventListener('visibilitychange', syncConnection);
    };
  }, [load, name, token]));
  return { refreshing, onRefresh: useCallback(() => load(true), [load]), enabled: !!token && !!config() };
}
