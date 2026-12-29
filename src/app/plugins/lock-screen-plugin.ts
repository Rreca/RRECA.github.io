import { registerPlugin } from '@capacitor/core';

export interface LockScreenAction {
  type: 'DONE' | 'START' | 'WIDGET_START' | 'TV_DONE' | 'MICRO';
  title?: string;
  receipt?: string;
  knotId: string;
  at: number;
}

export interface LockScreenPluginInterface {
  setEnabled(options: { enabled: boolean }): Promise<void>;
  isEnabled(): Promise<{ enabled: boolean }>;
  refresh(): Promise<void>;
  consumePendingActions(): Promise<{ actions: LockScreenAction[] }>;
  acknowledgeTv(data: { receipt: string; done: boolean }): Promise<void>;
  addListener(
    eventName: 'lockScreenAction',
    callback: () => void
  ): Promise<{ remove: () => Promise<void> }>;
}

const LockScreenPlugin = registerPlugin<LockScreenPluginInterface>('LockScreenPlugin');
export default LockScreenPlugin;
