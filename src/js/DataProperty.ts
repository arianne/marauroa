/**
 * Defines a data property instead of invoking the special __proto__ setter.
 */
export function defineDataProperty(object: object, key: string, value: any): void {
  Object.defineProperty(object, key, {
    configurable: true,
    enumerable: true,
    writable: true,
    value
  });
}

/**
 * Reserved keys are not allowed to name maps or slots that may delegate to
 * class/object prototypes rather than an ordinary instance-owned dictionary.
 */
export function isSafeMapName(key: string): boolean {
  return key !== "__proto__" && key !== "constructor" && key !== "prototype";
}
