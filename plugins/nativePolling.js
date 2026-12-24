import { Capacitor, CapacitorHttp } from '@capacitor/core'
import { Polling } from 'engine.io-client/build/esm/transports/polling.js'
import { hasCustomHeaders, mergeHeaders } from '@/utils/customHeaders'

/**
 * On iOS, redirects are not followed when custom headers are sent (URLSession would resend them to another host).
 * A redirect answer then fails the poll or write, because only status 200 is accepted.
 * @param {Object} [extraHeaders] - the socket's custom headers
 * @returns {boolean}
 */
function disableRedirectsFor(extraHeaders) {
  return Capacitor.getPlatform() === 'ios' && hasCustomHeaders(extraHeaders)
}

/**
 * Long-polling transport that sends requests through CapacitorHttp, so the custom headers
 * (set in the socket's extraHeaders) reach the server. Used only on native when the server has custom headers.
 */
class NativePolling extends Polling {
  /**
   * @protected
   */
  doPoll() {
    if (this.readyState === 'closed') return

    CapacitorHttp.get({
      url: this.uri(),
      headers: mergeHeaders(this.opts.extraHeaders, { Accept: '*/*' }),
      disableRedirects: disableRedirectsFor(this.opts.extraHeaders),
      readTimeout: 60000,
      responseType: 'text'
    })
      .then((res) => {
        if (this.readyState === 'closed') return
        if (res.status !== 200) {
          this.onError('poll failed', res.status)
          return
        }
        const data = typeof res.data === 'string' ? res.data : JSON.stringify(res.data)
        this.onData(data)
      })
      .catch((err) => {
        this.onError('poll error', err?.message || 'unknown')
      })
  }

  /**
   * @param {string} data - encoded payload
   * @param {Function} fn - called once the payload is written
   * @protected
   */
  doWrite(data, fn) {
    CapacitorHttp.post({
      url: this.uri(),
      headers: mergeHeaders(this.opts.extraHeaders, { 'Content-Type': 'text/plain;charset=UTF-8' }),
      disableRedirects: disableRedirectsFor(this.opts.extraHeaders),
      data,
      responseType: 'text'
    })
      .then((res) => {
        if (res.status !== 200) {
          this.onError('write failed', res.status)
          return
        }
        fn()
      })
      .catch((err) => {
        this.onError('write error', err?.message || 'unknown')
      })
  }
}

export default NativePolling
