using System;
using System.Collections.Generic;
using System.IO;
using System.Net.Sockets;
using System.Runtime.InteropServices;
using System.Text;

namespace DuoObexPush
{
    internal static class Program
    {
        private const int AF_BTH = 32;
        private const int SOCK_STREAM = 1;
        private const int BTHPROTO_RFCOMM = 3;
        private const int SOL_SOCKET = 0xFFFF;
        private const int SO_SNDTIMEO = 0x1005;
        private const int SO_RCVTIMEO = 0x1006;
        private const int SOL_RFCOMM = 0x03;
        private const int SO_BTH_AUTHENTICATE = unchecked((int)0x80000001);
        private static readonly IntPtr INVALID_SOCKET = new IntPtr(-1);
        private static readonly Guid OBEX_OPP_UUID = new Guid("00001105-0000-1000-8000-00805F9B34FB");

        [StructLayout(LayoutKind.Sequential)]
        private struct WSADATA
        {
            public ushort wVersion;
            public ushort wHighVersion;
            public ushort iMaxSockets;
            public ushort iMaxUdpDg;
            public IntPtr lpVendorInfo;
            [MarshalAs(UnmanagedType.ByValTStr, SizeConst = 257)]
            public string szDescription;
            [MarshalAs(UnmanagedType.ByValTStr, SizeConst = 129)]
            public string szSystemStatus;
        }

        // Exact Win32 <ws2bth.h> #pragma pack(1) layout: 2 + 8 + 16 + 4 = 30 bytes!
        [StructLayout(LayoutKind.Sequential, Pack = 1)]
        private struct SOCKADDR_BTH
        {
            public ushort addressFamily;
            public ulong btAddr;
            public Guid serviceClassId;
            public uint port;
        }

        [StructLayout(LayoutKind.Sequential)]
        private struct BLOB
        {
            public uint cbSize;
            public IntPtr pBlobData;
        }

        [StructLayout(LayoutKind.Sequential, CharSet = CharSet.Unicode)]
        private struct WSAQUERYSET
        {
            public uint dwSize;
            public string lpszServiceInstanceName;
            public IntPtr lpServiceClassId;
            public IntPtr lpVersion;
            public string lpszComment;
            public uint dwNameSpace;
            public IntPtr lpNSProviderId;
            public string lpszContext;
            public uint dwNumberOfProtocols;
            public IntPtr lpafpProtocols;
            public string lpszQueryString;
            public uint dwNumberOfCsAddrs;
            public IntPtr lpcsaBuffer;
            public uint dwOutputFlags;
            public IntPtr lpBlob;
        }

        [StructLayout(LayoutKind.Sequential)]
        private struct SOCKET_ADDRESS
        {
            public IntPtr lpSockaddr;
            public int iSockaddrLength;
        }

        [StructLayout(LayoutKind.Sequential)]
        private struct CSADDR_INFO
        {
            public SOCKET_ADDRESS LocalAddr;
            public SOCKET_ADDRESS RemoteAddr;
            public int iSocketType;
            public int iProtocol;
        }

        [DllImport("ws2_32.dll", SetLastError = true)]
        private static extern int WSAStartup(ushort wVersionRequested, out WSADATA lpWSAData);

        [DllImport("ws2_32.dll")]
        private static extern int WSACleanup();

        [DllImport("ws2_32.dll", SetLastError = true)]
        private static extern IntPtr socket(int af, int type, int protocol);

        [DllImport("ws2_32.dll", SetLastError = true)]
        private static extern int connect(IntPtr s, ref SOCKADDR_BTH name, int namelen);

        [DllImport("ws2_32.dll", SetLastError = true)]
        private static extern int send(IntPtr s, byte[] buf, int len, int flags);

        [DllImport("ws2_32.dll", SetLastError = true)]
        private static extern int recv(IntPtr s, byte[] buf, int len, int flags);

        [DllImport("ws2_32.dll", SetLastError = true)]
        private static extern int setsockopt(IntPtr s, int level, int optname, ref int optval, int optlen);

        [DllImport("ws2_32.dll", SetLastError = true)]
        private static extern int closesocket(IntPtr s);

        [DllImport("ws2_32.dll")]
        private static extern int WSAGetLastError();

        [DllImport("ws2_32.dll", CharSet = CharSet.Unicode, SetLastError = true)]
        private static extern int WSALookupServiceBegin(ref WSAQUERYSET lpqsRestrictions, uint dwControlFlags, out IntPtr lphLookup);

        [DllImport("ws2_32.dll", CharSet = CharSet.Unicode, SetLastError = true)]
        private static extern int WSALookupServiceNext(IntPtr hLookup, uint dwControlFlags, ref int lpdwBufferLength, IntPtr lpqsResults);

        [DllImport("ws2_32.dll", SetLastError = true)]
        private static extern int WSALookupServiceEnd(IntPtr hLookup);

        private static void Emit(string objJson)
        {
            Console.WriteLine(objJson);
            Console.Out.Flush();
        }

        private static string Esc(string s)
        {
            if (string.IsNullOrEmpty(s)) return "";
            return s.Replace("\\", "\\\\").Replace("\"", "\\\"").Replace("\r", "").Replace("\n", " ");
        }

        private static ulong ParseBtMac(string mac)
        {
            string clean = (mac ?? "").Replace(":", "").Replace("-", "").Trim();
            if (clean.Length != 12) throw new ArgumentException("Invalid Bluetooth MAC address: " + mac);
            return Convert.ToUInt64(clean, 16);
        }

        private static void SendAll(IntPtr sock, byte[] data)
        {
            int sent = 0;
            while (sent < data.Length)
            {
                int n = send(sock, sent == 0 ? data : Slice(data, sent, data.Length - sent), data.Length - sent, 0);
                if (n <= 0)
                {
                    int err = WSAGetLastError();
                    throw new IOException("RFCOMM send failed (WSA " + err + ")");
                }
                sent += n;
            }
        }

        private static byte[] Slice(byte[] src, int offset, int count)
        {
            byte[] dst = new byte[count];
            Buffer.BlockCopy(src, offset, dst, 0, count);
            return dst;
        }

        private static byte[] RecvExact(IntPtr sock, int count)
        {
            byte[] buf = new byte[count];
            int got = 0;
            while (got < count)
            {
                byte[] tmp = new byte[count - got];
                int n = recv(sock, tmp, tmp.Length, 0);
                if (n <= 0)
                {
                    int err = WSAGetLastError();
                    throw new IOException("RFCOMM recv failed/timeout (WSA " + err + ")");
                }
                Buffer.BlockCopy(tmp, 0, buf, got, n);
                got += n;
            }
            return buf;
        }

        private static byte[] RecvObexPacket(IntPtr sock)
        {
            byte[] hdr = RecvExact(sock, 3);
            int totalLen = (hdr[1] << 8) | hdr[2];
            if (totalLen < 3 || totalLen > 65535)
                throw new IOException("Invalid OBEX packet length: " + totalLen);
            byte[] pkt = new byte[totalLen];
            Buffer.BlockCopy(hdr, 0, pkt, 0, 3);
            if (totalLen > 3)
            {
                byte[] body = RecvExact(sock, totalLen - 3);
                Buffer.BlockCopy(body, 0, pkt, 3, body.Length);
            }
            return pkt;
        }

        private static uint LookupSdpRfcommChannel(string macColon)
        {
            IntPtr uuidPtr = Marshal.AllocHGlobal(16);
            IntPtr resPtr = Marshal.AllocHGlobal(8192);
            try
            {
                Marshal.Copy(OBEX_OPP_UUID.ToByteArray(), 0, uuidPtr, 16);
                var qs = new WSAQUERYSET
                {
                    dwSize = (uint)Marshal.SizeOf(typeof(WSAQUERYSET)),
                    lpServiceClassId = uuidPtr,
                    dwNameSpace = 16, // NS_BTH
                    lpszContext = "(" + macColon + ")"
                };
                IntPtr hLookup;
                // LUP_FLUSHCACHE (0x1000) | LUP_RETURN_ADDR (0x0100)
                int rc = WSALookupServiceBegin(ref qs, 0x1100, out hLookup);
                if (rc != 0) return 0;
                try
                {
                    int bufLen = 8192;
                    while (WSALookupServiceNext(hLookup, 0x0100, ref bufLen, resPtr) == 0)
                    {
                        var res = (WSAQUERYSET)Marshal.PtrToStructure(resPtr, typeof(WSAQUERYSET));
                        if (res.dwNumberOfCsAddrs > 0 && res.lpcsaBuffer != IntPtr.Zero)
                        {
                            var csa = (CSADDR_INFO)Marshal.PtrToStructure(res.lpcsaBuffer, typeof(CSADDR_INFO));
                            if (csa.RemoteAddr.lpSockaddr != IntPtr.Zero && csa.RemoteAddr.iSockaddrLength >= 30)
                            {
                                var sb = (SOCKADDR_BTH)Marshal.PtrToStructure(csa.RemoteAddr.lpSockaddr, typeof(SOCKADDR_BTH));
                                if (sb.port > 0 && sb.port <= 30) return sb.port;
                            }
                        }
                    }
                }
                finally
                {
                    WSALookupServiceEnd(hLookup);
                }
            }
            catch
            {
                // fallback to auto connect
            }
            finally
            {
                Marshal.FreeHGlobal(uuidPtr);
                Marshal.FreeHGlobal(resPtr);
            }
            return 0;
        }

        private static IntPtr OpenObexSocket(ulong btAddr, string macColon)
        {
            int sndTo = 15000;
            int rcvTo = 90000;

            IntPtr sock = socket(AF_BTH, SOCK_STREAM, BTHPROTO_RFCOMM);
            if (sock == INVALID_SOCKET)
                throw new IOException("socket(AF_BTH) failed: WSA " + WSAGetLastError());

            setsockopt(sock, SOL_SOCKET, SO_SNDTIMEO, ref sndTo, 4);
            setsockopt(sock, SOL_SOCKET, SO_RCVTIMEO, ref rcvTo, 4);

            var sa = new SOCKADDR_BTH
            {
                addressFamily = AF_BTH,
                btAddr = btAddr,
                serviceClassId = OBEX_OPP_UUID,
                port = 0
            };

            if (connect(sock, ref sa, Marshal.SizeOf(typeof(SOCKADDR_BTH))) == 0)
            {
                return sock;
            }

            int err1 = WSAGetLastError();
            closesocket(sock);

            uint sdpPort = LookupSdpRfcommChannel(macColon);
            if (sdpPort > 0)
            {
                IntPtr sock2 = socket(AF_BTH, SOCK_STREAM, BTHPROTO_RFCOMM);
                if (sock2 != INVALID_SOCKET)
                {
                    setsockopt(sock2, SOL_SOCKET, SO_SNDTIMEO, ref sndTo, 4);
                    setsockopt(sock2, SOL_SOCKET, SO_RCVTIMEO, ref rcvTo, 4);
                    var sa2 = new SOCKADDR_BTH
                    {
                        addressFamily = AF_BTH,
                        btAddr = btAddr,
                        serviceClassId = Guid.Empty,
                        port = sdpPort
                    };
                    if (connect(sock2, ref sa2, Marshal.SizeOf(typeof(SOCKADDR_BTH))) == 0)
                    {
                        return sock2;
                    }
                    closesocket(sock2);
                }
            }

            throw new IOException("Bluetooth RFCOMM OBEX connect failed (WSA " + err1 + ", sdpPort=" + sdpPort + ")");
        }

        private static int Main(string[] args)
        {
            if (args.Length < 2)
            {
                Emit("{\"type\":\"done\",\"ok\":false,\"error\":\"Usage: duo-obex-push.exe <BT_MAC> <FILE_PATH>\"}");
                return 2;
            }

            string mac = args[0].Trim();
            string filePath = args[1].Trim();
            if (!File.Exists(filePath))
            {
                Emit("{\"type\":\"done\",\"ok\":false,\"error\":\"File not found: " + Esc(filePath) + "\"}");
                return 3;
            }

            WSADATA wsa;
            if (WSAStartup(0x0202, out wsa) != 0)
            {
                Emit("{\"type\":\"done\",\"ok\":false,\"error\":\"WSAStartup failed\"}");
                return 4;
            }

            IntPtr sock = INVALID_SOCKET;
            try
            {
                ulong btAddr = ParseBtMac(mac);
                string fileName = Path.GetFileName(filePath);
                byte[] fileBytes = File.ReadAllBytes(filePath);
                int totalBytes = fileBytes.Length;

                Emit("{\"type\":\"progress\",\"percent\":10,\"state\":\"connecting\",\"fileName\":\"" + Esc(fileName) + "\"}");
                sock = OpenObexSocket(btAddr, mac);

                Emit("{\"type\":\"progress\",\"percent\":25,\"state\":\"obex_connect\",\"fileName\":\"" + Esc(fileName) + "\"}");
                // OBEX CONNECT: 0x80, length=7, version=0x10, flags=0x00, maxPacketLength=8192 (0x2000)
                SendAll(sock, new byte[] { 0x80, 0x00, 0x07, 0x10, 0x00, 0x20, 0x00 });
                byte[] connResp = RecvObexPacket(sock);
                if (connResp[0] != 0xA0 || connResp.Length < 7)
                {
                    throw new IOException("OBEX CONNECT rejected (code 0x" + connResp[0].ToString("X2") + ")");
                }

                int peerMaxPkt = (connResp[5] << 8) | connResp[6];
                int maxPkt = Math.Max(255, Math.Min(8192, peerMaxPkt));

                // Parse optional Connection Id (0xCB) from CONNECT response headers
                byte[] connIdBytes = null;
                int idx = 7;
                while (idx < connResp.Length)
                {
                    byte hi = connResp[idx];
                    int enc = hi & 0xC0;
                    if (enc == 0xC0) // 4-byte uint
                    {
                        if (hi == 0xCB && idx + 5 <= connResp.Length)
                        {
                            connIdBytes = Slice(connResp, idx + 1, 4);
                        }
                        idx += 5;
                    }
                    else if (enc == 0x80) // 1-byte
                    {
                        idx += 2;
                    }
                    else // length-prefixed
                    {
                        if (idx + 3 > connResp.Length) break;
                        int hLen = (connResp[idx + 1] << 8) | connResp[idx + 2];
                        idx += Math.Max(3, hLen);
                    }
                }

                byte[] nameUtf16Be = Encoding.BigEndianUnicode.GetBytes(fileName + "\0");
                int nameHdrLen = 3 + nameUtf16Be.Length;

                int offset = 0;
                bool firstPacket = true;
                while (offset < totalBytes || firstPacket)
                {
                    var ms = new MemoryStream();
                    // Placeholder 3 bytes for opcode + total length
                    ms.WriteByte(0x02);
                    ms.WriteByte(0x00);
                    ms.WriteByte(0x00);

                    if (firstPacket)
                    {
                        if (connIdBytes != null)
                        {
                            ms.WriteByte(0xCB);
                            ms.Write(connIdBytes, 0, 4);
                        }
                        // Name Header (0x01)
                        ms.WriteByte(0x01);
                        ms.WriteByte((byte)((nameHdrLen >> 8) & 0xFF));
                        ms.WriteByte((byte)(nameHdrLen & 0xFF));
                        ms.Write(nameUtf16Be, 0, nameUtf16Be.Length);

                        // Length Header (0xC3)
                        ms.WriteByte(0xC3);
                        ms.WriteByte((byte)((totalBytes >> 24) & 0xFF));
                        ms.WriteByte((byte)((totalBytes >> 16) & 0xFF));
                        ms.WriteByte((byte)((totalBytes >> 8) & 0xFF));
                        ms.WriteByte((byte)(totalBytes & 0xFF));
                    }

                    int headerBytesSoFar = (int)ms.Length;
                    int availBody = maxPkt - headerBytesSoFar - 3; // 3 bytes for Body/EndOfBody header
                    if (availBody < 16) availBody = 16;

                    int remaining = totalBytes - offset;
                    int chunkLen = Math.Min(remaining, availBody);
                    bool isFinal = (offset + chunkLen) >= totalBytes;

                    byte bodyTag = isFinal ? (byte)0x49 : (byte)0x48;
                    int bodyHdrLen = 3 + chunkLen;
                    ms.WriteByte(bodyTag);
                    ms.WriteByte((byte)((bodyHdrLen >> 8) & 0xFF));
                    ms.WriteByte((byte)(bodyHdrLen & 0xFF));
                    if (chunkLen > 0)
                    {
                        ms.Write(fileBytes, offset, chunkLen);
                    }

                    byte[] pkt = ms.ToArray();
                    pkt[0] = isFinal ? (byte)0x82 : (byte)0x02;
                    pkt[1] = (byte)((pkt.Length >> 8) & 0xFF);
                    pkt[2] = (byte)(pkt.Length & 0xFF);

                    SendAll(sock, pkt);
                    offset += chunkLen;
                    firstPacket = false;

                    int pct = totalBytes == 0 ? 95 : Math.Min(95, 30 + (int)((offset * 65L) / Math.Max(1, totalBytes)));
                    Emit("{\"type\":\"progress\",\"percent\":" + pct + ",\"sent\":" + offset + ",\"total\":" + totalBytes + ",\"state\":\"" + (isFinal ? "awaiting_accept" : "sending") + "\"}");

                    byte[] resp = RecvObexPacket(sock);
                    byte code = resp[0];
                    if (isFinal)
                    {
                        if (code == 0xA0)
                        {
                            // Send clean DISCONNECT (0x81)
                            try { SendAll(sock, new byte[] { 0x81, 0x00, 0x03 }); } catch { }
                            Emit("{\"type\":\"done\",\"ok\":true,\"percent\":100,\"state\":\"accepted\",\"fileName\":\"" + Esc(fileName) + "\"}");
                            return 0;
                        }
                        if (code == 0xC3 || code == 0xD3)
                        {
                            Emit("{\"type\":\"done\",\"ok\":false,\"declined\":true,\"error\":\"Thiết bị nhận đã từ chối tệp (OBEX 0x" + code.ToString("X2") + ")\"}");
                            return 5;
                        }
                        throw new IOException("OBEX PUT final returned 0x" + code.ToString("X2"));
                    }
                    else
                    {
                        if (code != 0x90 && code != 0xA0)
                        {
                            if (code == 0xC3 || code == 0xD3)
                            {
                                Emit("{\"type\":\"done\",\"ok\":false,\"declined\":true,\"error\":\"Thiết bị nhận đã từ chối tệp (OBEX 0x" + code.ToString("X2") + ")\"}");
                                return 5;
                            }
                            throw new IOException("OBEX PUT continue rejected (0x" + code.ToString("X2") + ")");
                        }
                    }
                }

                Emit("{\"type\":\"done\",\"ok\":true,\"percent\":100,\"state\":\"done\"}");
                return 0;
            }
            catch (Exception ex)
            {
                Emit("{\"type\":\"done\",\"ok\":false,\"error\":\"" + Esc(ex.Message) + "\"}");
                return 1;
            }
            finally
            {
                if (sock != INVALID_SOCKET) closesocket(sock);
                WSACleanup();
            }
        }
    }
}
