import { Injectable } from '@angular/core';
import { Platform } from '@ionic/angular/standalone';
import { RulesService } from './rules.service';
import { StoreService } from './store.service';
import { TimerService } from './timer.service';
import LockScreenPlugin, { LockScreenAction } from '../plugins/lock-screen-plugin';

const ENABLED_KEY = 'nudos_lockscreen_enabled_v1';

/**
 * Acceso rápido desde la pantalla de bloqueo (solo Android).
 * El lado nativo publica la notificación y encola las acciones (Hecho / Empezar 5 min);
 * este servicio las aplica con la lógica existente (RulesService) al abrir la app.
 */
@Injectable({ providedIn: 'root' })
export class LockScreenService {
  private readonly isAndroid: boolean;

  constructor(
    private rules: RulesService,
    private store: StoreService,
    private timer: TimerService,
    private platform: Platform,
  ) {
    this.isAndroid = this.platform.is('android');
    if (!this.isAndroid) return;

    // Sincronizar la preferencia guardada con el lado nativo y aplicar acciones pendientes
    void LockScreenPlugin.setEnabled({ enabled: this.isEnabled() }).catch(() => {});
    void this.applyPendingActions();
    this.platform.resume.subscribe(() => void this.applyPendingActions());
    LockScreenPlugin.addListener('lockScreenAction', () => void this.applyPendingActions()).catch(() => {});
  }

  get supported(): boolean {
    return this.isAndroid;
  }

  isEnabled(): boolean {
    return localStorage.getItem(ENABLED_KEY) === '1';
  }

  async setEnabled(enabled: boolean): Promise<void> {
    localStorage.setItem(ENABLED_KEY, enabled ? '1' : '0');
    if (!this.isAndroid) return;
    await LockScreenPlugin.setEnabled({ enabled });
  }

  async applyPendingActions(): Promise<void> {
    let actions: LockScreenAction[] = [];
    try {
      actions = (await LockScreenPlugin.consumePendingActions()).actions ?? [];
    } catch {
      return;
    }
    for (const a of actions) {
      try {
        const knot = this.store.getKnotById(a.knotId);
        if (a.type === 'MICRO' && !knot && a.title?.trim()) {
          this.store.createKnot({
            id: a.knotId, title: a.title.trim(), status: 'UNLOCKABLE',
            blockReason: 'NONE', context: 'ANY', weight: 1, impact: 3,
            estMinutes: 2, createdAt: a.at, updatedAt: a.at, lastTouchedAt: a.at,
          });
          continue;
        }
        if (!knot) continue;
        if (a.type === 'TV_DONE' && (knot.status === 'DOING' || knot.status === 'UNLOCKABLE')) {
          this.rules.transitionToDone(a.knotId, true);
        } else if (a.type === 'DONE' && knot.status !== 'DONE') {
          this.timer.stop('DONE_FROM_NOTIFICATION');
          this.rules.transitionToDone(a.knotId, true);
        } else if (a.type === 'START' && knot.status === 'UNLOCKABLE') {
          this.rules.transitionToDoing(a.knotId);
        }
      } catch {
        // Regla de negocio no cumplida (p. ej. ya hay un EN PROGRESO): se ignora
      }
    }
    if (actions.length) {
      try { await LockScreenPlugin.refresh(); } catch { /* ignore */ }
    }
  }
}
