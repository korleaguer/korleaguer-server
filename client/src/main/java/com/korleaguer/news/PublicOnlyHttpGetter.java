package com.korleaguer.news;

import java.io.IOException;
import java.net.Inet4Address;
import java.net.Inet6Address;
import java.net.InetAddress;
import java.net.URI;
import java.net.UnknownHostException;
import java.util.Map;

/**
 * 바깥 사이트만 받게 하는 덧씌우개(이슈 #550). 요청을 보내기 전에 주소의 호스트를 IP로 풀어, 하나라도 서버 안쪽 주소면
 * 보내지 않고 IOException으로 끝낸다. 피드에 적힌 기사·사진 주소나 리다이렉트가 이 서버 자신, 도커 망의 DB·API,
 * 공유기 안 기기를 가리켜도 요청이 나가지 않는다.
 * <p>
 * PoliteFetcher는 robots.txt, 본 요청, 리다이렉트로 옮겨 간 주소를 모두 HttpGetter 한 번씩으로 보내므로 여기 한 곳에서 다 걸린다.
 * 막힌 요청은 PoliteFetcher가 연결 실패와 같게 다뤄 그 사이트를 쉰다.
 * <p>
 * 한계: 확인할 때와 실제로 연결할 때 이름을 따로 풀기 때문에, 그 사이에 DNS 답을 바꾸는 사이트(DNS 리바인딩)는 막지 못한다.
 */
public class PublicOnlyHttpGetter implements HttpGetter {

    /** 호스트 이름을 IP로 푼다(테스트에서 가짜로 바꿔 끼운다) */
    @FunctionalInterface
    public interface Resolver {
        InetAddress[] resolve(String host) throws UnknownHostException;
    }

    private final HttpGetter delegate;
    private final Resolver resolver;

    public PublicOnlyHttpGetter(HttpGetter delegate) {
        this(delegate, InetAddress::getAllByName);
    }

    public PublicOnlyHttpGetter(HttpGetter delegate, Resolver resolver) {
        this.delegate = delegate;
        this.resolver = resolver;
    }

    @Override
    public Reply get(URI uri, Map<String, String> headers) throws IOException {
        String host = uri.getHost();
        if (host == null || host.isBlank()) {
            throw new IOException("no host in " + uri);
        }
        // IPv6 주소는 URI가 대괄호째로 준다([::1])
        String name = host.startsWith("[") && host.endsWith("]") ? host.substring(1, host.length() - 1) : host;
        for (InetAddress address : resolver.resolve(name)) {
            if (isInternal(address)) {
                throw new IOException("not a public address: " + host);
            }
        }
        return delegate.get(uri, headers);
    }

    /** 바깥 인터넷 주소가 아닌가: 이 컴퓨터 자신, 사설 대역, 링크 로컬(클라우드 메타데이터 주소 포함), 통신사 공유 대역, 예약 대역 */
    static boolean isInternal(InetAddress address) {
        if (address.isAnyLocalAddress() || address.isLoopbackAddress() || address.isLinkLocalAddress()
                || address.isSiteLocalAddress() || address.isMulticastAddress()) {
            return true;
        }
        byte[] b = address.getAddress();
        if (address instanceof Inet4Address) {
            return isInternalV4(b[0] & 0xff, b[1] & 0xff);
        }
        if (address instanceof Inet6Address v6) {
            // fc00::/7(사설 IPv6)
            if ((b[0] & 0xfe) == 0xfc) {
                return true;
            }
            // ::a.b.c.d(IPv4를 그대로 담은 옛 모양)는 담긴 IPv4로 다시 본다. ::ffff:a.b.c.d는 자바가 처음부터 IPv4로 준다
            if (v6.isIPv4CompatibleAddress()) {
                try {
                    return isInternal(InetAddress.getByAddress(new byte[]{b[12], b[13], b[14], b[15]}));
                } catch (UnknownHostException e) {
                    return true;
                }
            }
        }
        return false;
    }

    /**
     * InetAddress가 따로 알려 주지 않는 IPv4 대역: 0.0.0.0/8, 100.64.0.0/10(통신사 공유), 240.0.0.0/4(예약·브로드캐스트).
     * 시험용 198.18.0.0/15는 막지 않는다. 개발 PC의 프록시 도구가 바깥 사이트를 이 대역의 가짜 주소로 풀어 주는 일이 있다.
     */
    private static boolean isInternalV4(int first, int second) {
        return first == 0
                || (first == 100 && second >= 64 && second <= 127)
                || first >= 240;
    }
}
