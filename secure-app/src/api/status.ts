import { api } from './client';

/** True only when the server itself says "running". Rejects when it can't be reached. */
export async function isSystemRunning(signal: AbortSignal): Promise<boolean> {
  const { data } = await api.GET('/api/visitor/status', { signal });
  return data?.status === 'running';
}
