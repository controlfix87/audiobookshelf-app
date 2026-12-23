import { Capacitor } from '@capacitor/core'

// Media proxy prefixes used in place of the server address for WebView requests (<img>, PDF, ebook files)
export const IOS_MEDIA_PROXY_PREFIX = 'abs-server://localhost'
export const ANDROID_MEDIA_PROXY_PATH = '/_abs_server_'

// Headers the app sets itself or that must never be sent as custom headers (case-insensitive). Cookie is allowed.
export const RESERVED_HEADER_NAMES = ['authorization', 'host', 'content-length', 'content-type', 'range', 'connection', 'transfer-encoding', 'x-refresh-token', 'user-agent', 'accept-encoding']

const HTTP_TOKEN_REGEX = /^[!#$%&'*+\-.^_`|~0-9A-Za-z]+$/
const PRINTABLE_ASCII_REGEX = /^[\x20-\x7E]+$/

/**
 * @param {Object} customHeaders
 * @returns {boolean}
 */
export function hasCustomHeaders(customHeaders) {
  return !!customHeaders && typeof customHeaders === 'object' && Object.keys(customHeaders).length > 0
}

/**
 * Returns a copy so that a config never shares its customHeaders object with another config or the store
 * @param {Object|null|undefined} customHeaders
 * @returns {Object|null}
 */
export function copyCustomHeaders(customHeaders) {
  return customHeaders && typeof customHeaders === 'object' ? { ...customHeaders } : null
}

/**
 * Media proxy prefix for WebView requests
 * @returns {string}
 */
export function getMediaProxyPrefix() {
  if (Capacitor.getPlatform() === 'ios') return IOS_MEDIA_PROXY_PREFIX
  return `${window.location.origin}${ANDROID_MEDIA_PROXY_PATH}`
}

/**
 * True for the iOS media proxy address (native adds the token and custom headers itself)
 * @param {string} url
 * @returns {boolean}
 */
export function isIosMediaProxyUrl(url) {
  return typeof url === 'string' && url.startsWith(IOS_MEDIA_PROXY_PREFIX)
}

/**
 * Maps an iOS media proxy URL back to the real server URL. Other URLs are returned unchanged.
 * @param {string} url
 * @param {string} serverAddress
 * @returns {string}
 */
export function mediaProxyUrlToServerUrl(url, serverAddress) {
  if (!isIosMediaProxyUrl(url) || !serverAddress) return url
  return `${serverAddress}${url.slice(IOS_MEDIA_PROXY_PREFIX.length)}`
}

/**
 * Merges custom headers with the headers the app sets. App headers win on a case-insensitive name clash.
 * Reserved names are never taken from the custom headers.
 * @param {Object|null} customHeaders
 * @param {Object} [appHeaders={}]
 * @returns {Object}
 */
export function mergeHeaders(customHeaders, appHeaders = {}) {
  const appNames = Object.keys(appHeaders).map((name) => name.toLowerCase())
  const merged = {}
  for (const [name, value] of Object.entries(customHeaders || {})) {
    const lower = name.toLowerCase()
    if (RESERVED_HEADER_NAMES.includes(lower) || appNames.includes(lower)) continue
    merged[name] = value
  }
  return { ...merged, ...appHeaders }
}

/**
 * True when the URL is on the server address (scheme, host, port and base path). Other hosts never get custom headers.
 * @param {string} url
 * @param {string} serverAddress
 * @returns {boolean}
 */
export function isUrlOnServer(url, serverAddress) {
  try {
    const target = new URL(url)
    const server = new URL(serverAddress)
    if (target.protocol !== server.protocol || target.host !== server.host) return false
    const basePath = server.pathname.replace(/\/$/, '')
    if (!basePath) return true
    return target.pathname === basePath || target.pathname.startsWith(`${basePath}/`)
  } catch (error) {
    return false
  }
}

/**
 * Headers for a request to url made with the server connection config. Custom headers are added only for URLs on that server.
 * @param {{ address: string, customHeaders?: Object }} serverConnectionConfig
 * @param {string} url
 * @param {Object} [appHeaders={}]
 * @returns {Object}
 */
export function getRequestHeaders(serverConnectionConfig, url, appHeaders = {}) {
  if (!hasCustomHeaders(serverConnectionConfig?.customHeaders) || !isUrlOnServer(url, serverConnectionConfig.address)) {
    return appHeaders
  }
  return mergeHeaders(serverConnectionConfig.customHeaders, appHeaders)
}

/**
 * Validates a custom header entered by the user.
 * @param {string} rawName
 * @param {string} rawValue
 * @param {string[]} [otherNames=[]] names of the other custom headers (the one being edited excluded)
 * @returns {{ name?: string, value?: string, error?: 'name'|'reserved'|'duplicate'|'value' }}
 */
export function validateCustomHeader(rawName, rawValue, otherNames = []) {
  const name = (rawName || '').trim()
  const value = (rawValue || '').trim()
  if (!name || !HTTP_TOKEN_REGEX.test(name)) return { error: 'name' }
  const lower = name.toLowerCase()
  if (RESERVED_HEADER_NAMES.includes(lower)) return { error: 'reserved' }
  if (otherNames.some((other) => other.toLowerCase() === lower)) return { error: 'duplicate' }
  if (!value || !PRINTABLE_ASCII_REGEX.test(value)) return { error: 'value' }
  return { name, value }
}
