import React from 'react';
import { View, Pressable, StyleSheet } from 'react-native';
import { LocalizedText as Text } from './LocalizedText';
import { colors, fonts } from '../../theme';

export default function JournalHistoryMore({ history }) {
  if (!history.hasMore && !history.error) return null;
  return <View style={styles.container}>
    {history.error ? <Text style={styles.label}>{history.error}</Text> : null}
    {history.hasMore ? <Pressable accessibilityRole="button" disabled={history.loading}
      onPress={history.loadMore} style={styles.button}>
      <Text style={styles.label}>{history.loading ? 'Loading older meals' : 'Load older meals'}</Text>
    </Pressable> : null}
  </View>;
}

const styles = StyleSheet.create({
  container: { alignItems: 'center', marginTop: 12 },
  button: { paddingHorizontal: 16, paddingVertical: 12 },
  label: { color: colors.tealDark, fontFamily: fonts.semibold, fontSize: 13 },
});
