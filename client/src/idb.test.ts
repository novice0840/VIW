import 'fake-indexeddb/auto';
import { IDBFactory } from 'fake-indexeddb';
import { afterEach, beforeEach, describe, expect, it } from 'vitest';
import { request, transactionDone } from './idb';

const STORE = 'items';

describe('transactionDone', () => {
  let db: IDBDatabase;

  beforeEach(async () => {
    globalThis.indexedDB = new IDBFactory();
    const req = indexedDB.open('test', 1);
    req.onupgradeneeded = () => req.result.createObjectStore(STORE);
    db = await request(req);
  });

  afterEach(() => db.close());

  it('커밋되면 resolve하고 값이 남는다', async () => {
    const tx = db.transaction(STORE, 'readwrite');
    tx.objectStore(STORE).put('a', 1);
    await transactionDone(tx);

    const read = db.transaction(STORE, 'readonly');
    expect(await request(read.objectStore(STORE).get(1))).toBe('a');
  });

  // error 이벤트 시점의 tx.error는 아직 null이다. abort까지 기다려야 원인이 담긴다.
  it('요청이 실패해 abort되면 그 원인으로 reject하고 변경을 되돌린다', async () => {
    const seed = db.transaction(STORE, 'readwrite');
    seed.objectStore(STORE).put('a', 1);
    await transactionDone(seed);

    const tx = db.transaction(STORE, 'readwrite');
    const store = tx.objectStore(STORE);
    store.put('b', 2);
    store.add('dup', 1); // 이미 있는 키 → ConstraintError
    await expect(transactionDone(tx)).rejects.toMatchObject({ name: 'ConstraintError' });

    const read = db.transaction(STORE, 'readonly');
    expect(await request(read.objectStore(STORE).get(2))).toBeUndefined();
  });

  it('tx.abort()로 중단해도 reject한다', async () => {
    const tx = db.transaction(STORE, 'readwrite');
    tx.objectStore(STORE).put('a', 1);
    const done = transactionDone(tx);
    tx.abort();
    await expect(done).rejects.toThrow('트랜잭션이 중단됐다');
  });

  // 요청 실패를 preventDefault()로 처리하면 트랜잭션은 계속되고 커밋된다.
  it('취소된 요청 실패는 트랜잭션 실패가 아니다', async () => {
    const seed = db.transaction(STORE, 'readwrite');
    seed.objectStore(STORE).put('a', 1);
    await transactionDone(seed);

    const tx = db.transaction(STORE, 'readwrite');
    const store = tx.objectStore(STORE);
    store.add('dup', 1).onerror = (e) => e.preventDefault();
    store.put('b', 2);
    await transactionDone(tx);

    const read = db.transaction(STORE, 'readonly');
    expect(await request(read.objectStore(STORE).get(2))).toBe('b');
  });
});
