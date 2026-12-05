/** True when a join error should reveal the PIN field (not party/server full). */
export function joinErrorRequiresPin(message: string): boolean {
  return /invalid pin/i.test(message)
}
