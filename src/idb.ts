/**
 * @description IndexedDB의 콜백 기반 요청을 Promise로 감싸는 함수
 */
export function request<T>(req: IDBRequest<T>): Promise<T> {
  return new Promise((resolve, reject) => {
    req.onsuccess = () => resolve(req.result);
    req.onerror = () => reject(req.error);
  });
}

/**
 * @description 트랜잭션이 끝까지 커밋될 때까지 기다리는 함수
 *
 * 요청 하나의 onsuccess는 "그 요청이 처리됐다"일 뿐, 디스크에 반영됐다는 뜻이 아니다.
 * 쓰기는 트랜잭션의 oncomplete까지 기다려야 저장이 끝난 것이다.
 *
 * 실패는 abort로만 판단한다. 요청의 error 이벤트는 트랜잭션까지 버블링되지만
 * preventDefault()로 취소할 수 있어 트랜잭션 실패를 뜻하지 않는다. 취소되지 않은 error는
 * 반드시 abort로 이어지고, tx.error도 그때 채워진다 (error 이벤트 시점에는 아직 null이다).
 * 트랜잭션은 complete나 abort 중 하나로 반드시 끝나므로 이 둘만 들어도 Promise가 멈추지 않는다.
 */
export function transactionDone(tx: IDBTransaction): Promise<void> {
  return new Promise((resolve, reject) => {
    tx.oncomplete = () => resolve();
    // tx.abort()로 직접 중단하면 원인이 없어 tx.error가 null이다.
    tx.onabort = () => reject(tx.error ?? new Error('트랜잭션이 중단됐다'));
  });
}
