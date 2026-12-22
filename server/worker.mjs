const redirectUri = 'app.motif.player://soundcloud/callback'
const encoder = new TextEncoder()

function reply(status, body, retryAfter) {
  const headers = {
    'Cache-Control': 'no-store',
    'Content-Security-Policy': "default-src 'none'; frame-ancestors 'none'",
    'Strict-Transport-Security': 'max-age=31536000',
    'X-Content-Type-Options': 'nosniff',
  }
  if (retryAfter) headers['Retry-After'] = retryAfter
  return Response.json(body, { status, headers })
}

function authorized(request, key) {
  const expected = encoder.encode(`Bearer ${key}`)
  const actual = encoder.encode(request.headers.get('Authorization') ?? '')
  return actual.length === expected.length && crypto.subtle.timingSafeEqual(actual, expected)
}

function token(value) {
  return typeof value === 'string' && /^[!-~]{1,8192}$/.test(value)
}

function grant(input, env) {
  const form = new URLSearchParams({
    client_id: env.SC_CLIENT_ID,
    client_secret: env.SC_CLIENT_SECRET,
    redirect_uri: redirectUri,
    grant_type: input.grant_type,
  })
  if (input.grant_type === 'authorization_code') {
    if (Object.keys(input).length !== 4 || !token(input.code) || input.code.length > 2048 ||
        typeof input.code_verifier !== 'string' || !/^[A-Za-z0-9._~-]{43,128}$/.test(input.code_verifier)) return null
    form.set('code', input.code)
    form.set('code_verifier', input.code_verifier)
  } else if (input.grant_type === 'refresh_token') {
    if (Object.keys(input).length !== 3 || !token(input.refresh_token)) return null
    form.set('refresh_token', input.refresh_token)
  } else {
    return null
  }
  return form
}

export default {
  async fetch(request, env) {
    const url = new URL(request.url)
    if (url.protocol !== 'https:' || url.pathname !== '/token' || url.search) return reply(404, {})
    if (request.method !== 'POST') return reply(405, {})
    if (!env.SC_CLIENT_ID || !env.SC_CLIENT_SECRET || !/^[a-fA-F0-9]{64}$/.test(env.MOTIF_KEY ?? '') ||
        env.MOTIF_KEY === env.SC_CLIENT_SECRET || !env.EXCHANGES) return reply(503, {})
    if (request.headers.has('Origin') || !authorized(request, env.MOTIF_KEY)) return reply(401, {})
    const length = Number(request.headers.get('Content-Length'))
    if (!Number.isInteger(length) || length < 1 || length > 16384) return reply(413, {})
    const type = request.headers.get('Content-Type')?.split(';')[0].trim().toLowerCase()
    if (type !== 'application/json' || request.headers.has('Content-Encoding')) return reply(415, {})

    let form
    try {
      const input = await request.json()
      if (input?.client_id !== env.SC_CLIENT_ID) return reply(403, {})
      form = grant(input, env)
    } catch {
      return reply(400, {})
    }
    if (!form) return reply(400, {})

    try {
      const { success } = await env.EXCHANGES.limit({ key: 'personal' })
      if (!success) return reply(429, {}, '60')
      const response = await fetch('https://secure.soundcloud.com/oauth/token', {
        method: 'POST',
        headers: { Accept: 'application/json; charset=utf-8', 'Content-Type': 'application/x-www-form-urlencoded' },
        body: form.toString(),
        redirect: 'error',
        signal: AbortSignal.timeout(12000),
      })
      if (response.status === 429) {
        const seconds = response.headers.get('Retry-After') ?? ''
        return reply(429, {}, /^\d{1,8}$/.test(seconds) ? seconds : '60')
      }
      if (response.status === 400 || response.status === 401) return reply(400, {})
      if (!response.ok) return reply(502, {})

      // Never relay upstream headers, diagnostics, or extra account fields.
      const { access_token, refresh_token, expires_in } = await response.json()
      if (!token(access_token) || !token(refresh_token) || !Number.isSafeInteger(expires_in) ||
          expires_in <= 0 || expires_in > 604800) return reply(502, {})
      return reply(200, { access_token, refresh_token, expires_in })
    } catch {
      return reply(502, {})
    }
  },
}
