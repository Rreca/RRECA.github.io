import { Component, Input, Output, EventEmitter } from '@angular/core';
import { CommonModule } from '@angular/common';
import { CdkDropList, CdkDrag, CdkDragHandle, CdkDragDrop } from '@angular/cdk/drag-drop';
import { ModalController, AlertController, IonButton } from '@ionic/angular/standalone';

import { Chain } from '../../models/chain.model';
import { Knot } from '../../models/knot.model';
import { ChainService } from '../../services/chain.service';
import { StoreService } from '../../services/store.service';
import { RulesService } from '../../services/rules.service';
import { TimerService } from '../../services/timer.service';
import { FocusTimerModalComponent } from '../focus-timer-modal/focus-timer-modal.component';
import { KnotDetailModalComponent } from '../knot-detail-modal/knot-detail-modal.component';

@Component({
  selector: 'app-chain-view',
  templateUrl: './chain-view.component.html',
  styleUrls: ['./chain-view.component.scss'],
  standalone: true,
  imports: [CommonModule, IonButton, CdkDropList, CdkDrag, CdkDragHandle],
})
export class ChainViewComponent {
  @Input() chains: Chain[] = [];
  @Input() set visibleKnotIds(ids: ReadonlySet<string>) {
    this.visibleIds = ids;
    for (const id of this.selectedIds) {
      if (!ids.has(id)) this.selectedIds.delete(id);
    }
  }

  private visibleIds?: ReadonlySet<string>;
  private selectedIds = new Set<string>();

  @Output() knotTapped = new EventEmitter<string>();
  @Output() refresh = new EventEmitter<void>();

  constructor(
    private chainService: ChainService,
    private rulesService: RulesService,
    private store: StoreService,
    private timerService: TimerService,
    private modalController: ModalController,
    private alertController: AlertController,
  ) {}

  private static readonly COLLAPSED_KEY = 'nudos_ui_collapsed_chains';
  private collapsed = new Set<string>(ChainViewComponent.loadCollapsed());

  private static loadCollapsed(): string[] {
    try {
      const raw = localStorage.getItem(ChainViewComponent.COLLAPSED_KEY);
      const arr = raw ? JSON.parse(raw) : [];
      return Array.isArray(arr) ? arr : [];
    } catch {
      return [];
    }
  }

  isCollapsed(chainId: string): boolean {
    return this.collapsed.has(chainId);
  }

  toggleCollapse(chainId: string): void {
    if (!this.collapsed.delete(chainId)) {
      this.collapsed.add(chainId);
    }
    try {
      localStorage.setItem(ChainViewComponent.COLLAPSED_KEY, JSON.stringify([...this.collapsed]));
    } catch { /* ignore */ }
  }

  getDoneCount(chainId: string): number {
    return this.getKnots(chainId).filter(k => k.status === 'DONE').length;
  }

  getKnots(chainId: string): Knot[] {
    const knots = this.chainService.getChainKnots(chainId);
    const visibleIds = this.visibleIds;
    return visibleIds ? knots.filter(k => visibleIds.has(k.id)) : knots;
  }

  trackById(_index: number, item: { id: string }): string {
    return item.id;
  }

  isSelected(id: string): boolean {
    return this.selectedIds.has(id);
  }

  toggleSelected(id: string): void {
    if (!this.selectedIds.delete(id)) this.selectedIds.add(id);
  }

  canMove(chainId: string, direction: -1 | 1): boolean {
    const knots = this.getKnots(chainId);
    return knots.some((k, i) => this.isSelected(k.id) &&
      knots[i + direction] && !this.isSelected(knots[i + direction].id));
  }

  moveSelected(chainId: string, direction: -1 | 1): void {
    const ids = this.getKnots(chainId).map(k => k.id);
    let changed = false;
    for (let i = direction === -1 ? 1 : ids.length - 2;
         i >= 0 && i < ids.length; i -= direction) {
      const adjacent = i + direction;
      if (this.isSelected(ids[i]) && !this.isSelected(ids[adjacent])) {
        [ids[i], ids[adjacent]] = [ids[adjacent], ids[i]];
        changed = true;
      }
    }
    if (changed) {
      this.chainService.reorderVisibleKnots(chainId, ids);
      this.refresh.emit();
    }
  }

  async confirmDelete(chain: Chain): Promise<void> {
    const alert = await this.alertController.create({
      header: 'Eliminar cadena',
      message: 'Las tareas se conservarán y quedarán sin cadena.',
      buttons: [
        { text: 'Cancelar', role: 'cancel' },
        { text: 'Eliminar', role: 'destructive', handler: () => {
          for (const knot of this.chainService.getChainKnots(chain.id)) {
            this.selectedIds.delete(knot.id);
          }
          this.chainService.deleteChain(chain.id);
          this.refresh.emit();
        } },
      ],
    });
    await alert.present();
  }

  async onNodeTap(knotId: string): Promise<void> {
    const modal = await this.modalController.create({
      component: KnotDetailModalComponent,
      componentProps: { knotId },
    });
    await modal.present();
    await modal.onDidDismiss();
    this.refresh.emit();
  }

  async startKnot(knotId: string, event: Event): Promise<void> {
    event.stopPropagation();
    try {
      this.rulesService.transitionToDoing(knotId);
      this.refresh.emit();
    } catch (error: any) {
      const alert = await this.alertController.create({
        message: error.message,
        buttons: ['OK'],
      });
      await alert.present();
    }
  }

  markDone(knotId: string, event: Event): void {
    event.stopPropagation();
    this.rulesService.transitionToDone(knotId, true);
    this.refresh.emit();
  }

  async openTimer(knotId: string, event: Event): Promise<void> {
    event.stopPropagation();
    this.timerService.start(knotId);
    const modal = await this.modalController.create({
      component: FocusTimerModalComponent,
      componentProps: { knotId },
    });
    await modal.present();
  }

  getNodeState(knot: Knot, chainId: string): 'active' | 'done' | 'pending' {
    if (knot.status === 'DONE') {
      return 'done';
    }
    const knots = this.getKnots(chainId);
    const firstNonDone = knots.find(k => k.status !== 'DONE');
    if (firstNonDone && firstNonDone.id === knot.id) {
      return 'active';
    }
    return 'pending';
  }

  isAllDone(chainId: string): boolean {
    const knots = this.getKnots(chainId);
    return knots.length > 0 && knots.every(k => k.status === 'DONE');
  }

  onDrop(chainId: string, event: CdkDragDrop<Knot[]>): void {
    if (event.previousIndex === event.currentIndex) return;
    try {
      if (this.visibleIds) {
        const ids = this.getKnots(chainId).map(k => k.id);
        const [moved] = ids.splice(event.previousIndex, 1);
        ids.splice(event.currentIndex, 0, moved);
        this.chainService.reorderVisibleKnots(chainId, ids);
      } else {
        this.chainService.reorderKnot(chainId, event.previousIndex, event.currentIndex);
      }
      this.refresh.emit();
    } catch (err: any) {
      // Revert handled by Angular re-render from refresh
      this.refresh.emit();
    }
  }

  async changeStatus(knot: Knot, event: Event): Promise<void> {
    event.stopPropagation();
    const options: { value: string; label: string }[] = [
      { value: 'UNLOCKABLE', label: 'Desbloqueable' },
      { value: 'DOING', label: 'En progreso' },
      { value: 'SOMEDAY', label: 'Algún día' },
      { value: 'DONE', label: 'Hecho' },
    ].filter(o => o.value !== knot.status);

    const alert = await this.alertController.create({
      header: 'Cambiar estado',
      inputs: options.map(o => ({ type: 'radio' as const, label: o.label, value: o.value })),
      buttons: [
        { text: 'Cancelar', role: 'cancel' },
        {
          text: 'Aceptar',
          handler: (value: string) => {
            if (value) this.applyStatus(knot, value);
          },
        },
      ],
    });
    await alert.present();
  }

  private async applyStatus(knot: Knot, status: string): Promise<void> {
    try {
      switch (status) {
        case 'UNLOCKABLE':
          if (!this.rulesService.canMoveToUnlockable()) {
            throw new Error('Ya tenés 3 DESBLOQUEABLES.');
          }
          this.store.updateKnot({
            id: knot.id,
            status: 'UNLOCKABLE',
            nextStep: knot.nextStep || 'Hacer 1 paso mínimo',
            estMinutes: knot.estMinutes || 5,
            blockReason: knot.blockReason === 'NOT_TODAY' ? 'NO_START' : knot.blockReason,
          });
          break;
        case 'DOING':
          this.rulesService.transitionToDoing(knot.id);
          break;
        case 'SOMEDAY':
          this.rulesService.transitionToSomeday(knot.id);
          break;
        case 'DONE':
          this.rulesService.transitionToDone(knot.id, true);
          break;
      }
      this.refresh.emit();
    } catch (error: any) {
      const alert = await this.alertController.create({
        message: error.message,
        buttons: ['OK'],
      });
      await alert.present();
    }
  }

  getStatusLabel(status: string): string {
    const map: Record<string, string> = {
      BLOCKED: 'BLOQUEADO',
      UNLOCKABLE: 'DESBLOQUEABLE',
      DOING: 'EN PROGRESO',
      DONE: 'HECHO',
      SOMEDAY: 'ALGÚN DÍA',
      ARCHIVED: 'ARCHIVADO',
    };
    return map[status] ?? status;
  }
}
