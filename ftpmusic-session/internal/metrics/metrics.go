package metrics

import (
	"net/http"
	"strconv"
	"strings"
	"time"

	"github.com/prometheus/client_golang/prometheus"
	"github.com/prometheus/client_golang/prometheus/promhttp"
)

const namespace = "ftpmusic_session"

var (
	registry = prometheus.NewRegistry()

	gzipResponses = prometheus.NewCounterVec(prometheus.CounterOpts{
		Namespace: namespace,
		Name:      "gzip_responses_total",
		Help:      "JSON gzip middleware outcomes",
	}, []string{"outcome"})

	proxyUpstreamErrors = prometheus.NewCounterVec(prometheus.CounterOpts{
		Namespace: namespace,
		Name:      "proxy_upstream_errors_total",
		Help:      "ND reverse-proxy transport / ErrorHandler failures",
	}, []string{"reason"})

	proxyUpstreamStatus = prometheus.NewCounterVec(prometheus.CounterOpts{
		Namespace: namespace,
		Name:      "proxy_upstream_status_total",
		Help:      "Upstream HTTP status codes from ND pass-through",
	}, []string{"code"})

	httpRequests = prometheus.NewCounterVec(prometheus.CounterOpts{
		Namespace: namespace,
		Name:      "http_requests_total",
		Help:      "HTTP requests handled by the session gateway",
	}, []string{"handler", "method", "code"})

	httpDuration = prometheus.NewHistogramVec(prometheus.HistogramOpts{
		Namespace: namespace,
		Name:      "http_request_duration_seconds",
		Help:      "HTTP request latency by handler",
		Buckets:   prometheus.DefBuckets,
	}, []string{"handler"})

	ndReachable = prometheus.NewGauge(prometheus.GaugeOpts{
		Namespace: namespace,
		Name:      "nd_reachable",
		Help:      "1 when last ND ping succeeded, else 0",
	})

	partySessionsActive = prometheus.NewGauge(prometheus.GaugeOpts{
		Namespace: namespace,
		Name:      "party_sessions_active",
		Help:      "Active party sessions in KV",
	})

	partySessionsCreated = prometheus.NewCounter(prometheus.CounterOpts{
		Namespace: namespace,
		Name:      "party_sessions_created_total",
		Help:      "Party sessions created",
	})

	partySessionsEnded = prometheus.NewCounterVec(prometheus.CounterOpts{
		Namespace: namespace,
		Name:      "party_sessions_ended_total",
		Help:      "Party sessions ended",
	}, []string{"reason"})

	partyJoins = prometheus.NewCounterVec(prometheus.CounterOpts{
		Namespace: namespace,
		Name:      "party_joins_total",
		Help:      "Party join attempts",
	}, []string{"result"})

	partyMembersJoined = prometheus.NewCounterVec(prometheus.CounterOpts{
		Namespace: namespace,
		Name:      "party_members_joined_total",
		Help:      "Members joined by role",
	}, []string{"role"})

	partyMutations = prometheus.NewCounterVec(prometheus.CounterOpts{
		Namespace: namespace,
		Name:      "party_mutations_total",
		Help:      "Party control-plane mutations",
	}, []string{"op"})

	partyCASConflicts = prometheus.NewCounterVec(prometheus.CounterOpts{
		Namespace: namespace,
		Name:      "party_cas_conflicts_total",
		Help:      "CAS / revision conflicts by op",
	}, []string{"op"})

	partyGCExpired = prometheus.NewCounter(prometheus.CounterOpts{
		Namespace: namespace,
		Name:      "party_gc_expired_total",
		Help:      "Sessions expired by idle GC",
	})

	partyLibrary = prometheus.NewCounterVec(prometheus.CounterOpts{
		Namespace: namespace,
		Name:      "party_library_requests_total",
		Help:      "Party library proxy requests",
	}, []string{"op", "result"})

	sseSubscribers = prometheus.NewGaugeVec(prometheus.GaugeOpts{
		Namespace: namespace,
		Name:      "sse_subscribers",
		Help:      "Current SSE subscribers by role",
	}, []string{"role"})

	sseBroadcast = prometheus.NewCounterVec(prometheus.CounterOpts{
		Namespace: namespace,
		Name:      "sse_events_broadcast_total",
		Help:      "SSE events successfully queued to subscribers",
	}, []string{"event"})

	sseDropped = prometheus.NewCounterVec(prometheus.CounterOpts{
		Namespace: namespace,
		Name:      "sse_events_dropped_total",
		Help:      "SSE events dropped because subscriber buffer was full",
	}, []string{"event"})
)

func init() {
	registry.MustRegister(
		gzipResponses,
		proxyUpstreamErrors,
		proxyUpstreamStatus,
		httpRequests,
		httpDuration,
		ndReachable,
		partySessionsActive,
		partySessionsCreated,
		partySessionsEnded,
		partyJoins,
		partyMembersJoined,
		partyMutations,
		partyCASConflicts,
		partyGCExpired,
		partyLibrary,
		sseSubscribers,
		sseBroadcast,
		sseDropped,
	)
}

// Registry returns the Prometheus registry for /metrics.
func Registry() *prometheus.Registry { return registry }

// Handler serves Prometheus text exposition.
func Handler() http.Handler {
	return promhttp.HandlerFor(registry, promhttp.HandlerOpts{})
}

func IncGzip(outcome string) {
	gzipResponses.WithLabelValues(outcome).Inc()
}

func IncProxyError(reason string) {
	if reason == "" {
		reason = "unknown"
	}
	proxyUpstreamErrors.WithLabelValues(reason).Inc()
}

func IncProxyStatus(code int) {
	proxyUpstreamStatus.WithLabelValues(strconv.Itoa(code)).Inc()
}

func ObserveHTTP(handler, method string, code int, d time.Duration) {
	if handler == "" {
		handler = "other"
	}
	httpRequests.WithLabelValues(handler, normalizeMethod(method), strconv.Itoa(code)).Inc()
	httpDuration.WithLabelValues(handler).Observe(d.Seconds())
}

func normalizeMethod(method string) string {
	switch strings.ToUpper(strings.TrimSpace(method)) {
	case http.MethodGet:
		return http.MethodGet
	case http.MethodPost:
		return http.MethodPost
	case http.MethodPatch:
		return http.MethodPatch
	case http.MethodDelete:
		return http.MethodDelete
	case http.MethodPut:
		return http.MethodPut
	case http.MethodOptions:
		return http.MethodOptions
	case http.MethodHead:
		return http.MethodHead
	default:
		return "OTHER"
	}
}

func SetNDReachable(ok bool) {
	if ok {
		ndReachable.Set(1)
	} else {
		ndReachable.Set(0)
	}
}

func IncSessionCreated() {
	partySessionsCreated.Inc()
	partySessionsActive.Inc()
}

func IncSessionEnded(reason string) {
	if reason == "" {
		reason = "other"
	}
	partySessionsEnded.WithLabelValues(reason).Inc()
	partySessionsActive.Dec()
}

func SetSessionsActive(n float64) {
	partySessionsActive.Set(n)
}

func IncJoin(result string) {
	if result == "" {
		result = "error"
	}
	partyJoins.WithLabelValues(result).Inc()
}

func IncMemberJoined(role string) {
	partyMembersJoined.WithLabelValues(normalizeRole(role)).Inc()
}

func IncMutation(op string) {
	partyMutations.WithLabelValues(op).Inc()
}

func IncCASConflict(op string) {
	partyCASConflicts.WithLabelValues(op).Inc()
}

func IncGCExpired(n int) {
	if n <= 0 {
		return
	}
	partyGCExpired.Add(float64(n))
}

func IncLibrary(op, result string) {
	if result == "" {
		result = "error"
	}
	partyLibrary.WithLabelValues(op, result).Inc()
}

func AddSSESubscriber(role string, delta float64) {
	sseSubscribers.WithLabelValues(normalizeRole(role)).Add(delta)
}

func IncSSEBroadcast(event string) {
	sseBroadcast.WithLabelValues(normalizeEvent(event)).Inc()
}

func IncSSEDropped(event string) {
	sseDropped.WithLabelValues(normalizeEvent(event)).Inc()
}

func normalizeRole(role string) string {
	switch strings.ToLower(strings.TrimSpace(role)) {
	case "host":
		return "host"
	case "guest":
		return "guest"
	case "playbacknode", "playback_node", "playback-node":
		return "playbackNode"
	default:
		return "other"
	}
}

func normalizeEvent(event string) string {
	e := strings.ToLower(strings.TrimSpace(event))
	switch e {
	case "welcome", "delta", "projection", "ended", "heartbeat":
		return e
	default:
		if e == "" {
			return "other"
		}
		return e
	}
}

// ClassifyHandler maps a request path to a low-cardinality handler label.
func ClassifyHandler(path string) string {
	switch {
	case path == "/healthz":
		return "healthz"
	case path == "/metrics":
		return "metrics"
	case path == "/rest/ext/party/health":
		return "party_health"
	case strings.Contains(path, "/rest/ext/party/") && strings.HasSuffix(path, "/events"):
		return "party_events"
	case strings.Contains(path, "/rest/ext/party/") && strings.Contains(path, "/library/"):
		return "party_library"
	case strings.HasPrefix(path, "/rest/ext/party"):
		return "party_mutate"
	case strings.HasPrefix(path, "/rest/"):
		return "pass_through"
	case strings.HasPrefix(path, "/party"):
		return "spa"
	default:
		return "other"
	}
}
