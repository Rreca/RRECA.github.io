import { TestBed } from '@angular/core/testing';
import { RulesService } from './rules.service';
import { StoreService } from './store.service';
import { Knot } from '../models/knot.model';

describe('Widget focus changes', () => {
  const task = (id: string, status: Knot['status'] = 'UNLOCKABLE'): Knot => ({
    id, title: id, status, blockReason: 'NONE', context: 'ANY', weight: 3, impact: 3,
    createdAt: 1, updatedAt: 1, lastTouchedAt: 1,
  });

  beforeEach(() => localStorage.clear());
  afterEach(() => localStorage.clear());

  it('keeps one active task after successive starts and ignores stale choices', () => {
    const store = TestBed.inject(StoreService);
    const rules = TestBed.inject(RulesService);
    store.saveKnots([task('a'), task('b'), task('c'), task('d', 'DONE')]);
    for (const id of ['a', 'c', 'b', 'b', 'd', 'gone']) rules.startWidgetFocus(id);
    expect(store.getKnots().map(k => k.status)).toEqual(['UNLOCKABLE', 'DOING', 'UNLOCKABLE', 'DONE']);
  });

  it('swaps in one write with all three slots occupied', () => {
    const store = TestBed.inject(StoreService);
    const rules = TestBed.inject(RulesService);
    store.saveKnots([task('old', 'DOING'), task('a'), task('b'), task('c')]);
    const save = spyOn(store, 'saveKnots').and.callThrough();
    rules.startWidgetFocus('c');
    expect(save).toHaveBeenCalledTimes(1);
    expect(store.getKnots().map(k => k.status)).toEqual(['UNLOCKABLE', 'UNLOCKABLE', 'UNLOCKABLE', 'DOING']);
  });
});
