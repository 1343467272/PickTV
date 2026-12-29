using System;
using System.Collections.Generic;
using System.Linq;
using System.Net;
using System.Net.Sockets;
using System.Text;
using System.Threading.Tasks;
using System.Xml.Linq;

namespace PickTV.Player.Services;

/// <summary>
/// DLNA 设备信息
/// </summary>
public class DlnaDevice
{
    public string Name { get; set; } = string.Empty;
    public string Uuid { get; set; } = string.Empty;
    public string Location { get; set; } = string.Empty;
    public IPAddress IpAddress { get; set; } = IPAddress.None;
    public string ModelName { get; set; } = string.Empty;
    public string Manufacturer { get; set; } = string.Empty;
}

/// <summary>
/// DLNA 投屏服务
/// </summary>
public class DlnaCastService : IDisposable
{
    private UdpClient? _udpClient;
    private readonly List<DlnaDevice> _discoveredDevices = new();
    private const int SSDP_PORT = 1900;
    private const string SSDP_ADDRESS = "239.255.255.250";

    public event EventHandler<DlnaDevice>? DeviceDiscovered;
    public event EventHandler<string>? CastStatusChanged;

    /// <summary>
    /// 开始发现 DLNA 设备
    /// </summary>
    public async Task<List<DlnaDevice>> DiscoverDevicesAsync(int timeoutSeconds = 5)
    {
        _discoveredDevices.Clear();

        try
        {
            _udpClient = new UdpClient();
            _udpClient.Client.SetSocketOption(SocketOptionLevel.Socket, SocketOptionName.ReuseAddress, true);
            _udpClient.Client.Bind(new IPEndPoint(IPAddress.Any, 0));

            // 构建 M-SEARCH 消息
            var searchMessage = BuildSsdpSearchMessage();
            var searchBytes = Encoding.UTF8.GetBytes(searchMessage);

            // 发送到 SSDP 多播地址
            var multicastEndpoint = new IPEndPoint(IPAddress.Parse(SSDP_ADDRESS), SSDP_PORT);
            await _udpClient.SendAsync(searchBytes, searchBytes.Length, multicastEndpoint);

            // 监听响应
            var timeoutTask = Task.Delay(timeoutSeconds * 1000);
            var receiveTask = ReceiveResponsesAsync();

            await Task.WhenAny(receiveTask, timeoutTask);
        }
        catch (Exception ex)
        {
            System.Diagnostics.Debug.WriteLine($"DLNA 设备发现失败: {ex.Message}");
        }
        finally
        {
            _udpClient?.Close();
            _udpClient = null;
        }

        return new List<DlnaDevice>(_discoveredDevices);
    }

    private string BuildSsdpSearchMessage()
    {
        return "M-SEARCH * HTTP/1.1\r\n" +
               $"HOST: {SSDP_ADDRESS}:{SSDP_PORT}\r\n" +
               "MAN: \"ssdp:discover\"\r\n" +
               "MX: 3\r\n" +
               "ST: urn:schemas-upnp-org:device:MediaRenderer:1\r\n" +
               "\r\n";
    }

    private async Task ReceiveResponsesAsync()
    {
        try
        {
            while (_udpClient != null)
            {
                var result = await _udpClient.ReceiveAsync();
                var response = Encoding.UTF8.GetString(result.Buffer);

                if (response.Contains("MediaRenderer"))
                {
                    await ProcessSsdpResponseAsync(response, result.RemoteEndPoint.Address);
                }
            }
        }
        catch (Exception ex)
        {
            System.Diagnostics.Debug.WriteLine($"接收 SSDP 响应失败: {ex.Message}");
        }
    }

    private async Task ProcessSsdpResponseAsync(string response, IPAddress ipAddress)
    {
        try
        {
            // 解析 LOCATION 头
            var lines = response.Split(new[] { "\r\n", "\n" }, StringSplitOptions.RemoveEmptyEntries);
            var locationLine = lines.FirstOrDefault(l => l.StartsWith("LOCATION:", StringComparison.OrdinalIgnoreCase));

            if (locationLine != null)
            {
                var location = locationLine.Substring(9).Trim();
                var device = await GetDeviceInfoAsync(location, ipAddress);

                if (device != null && !_discoveredDevices.Any(d => d.Uuid == device.Uuid))
                {
                    _discoveredDevices.Add(device);
                    DeviceDiscovered?.Invoke(this, device);
                }
            }
        }
        catch (Exception ex)
        {
            System.Diagnostics.Debug.WriteLine($"处理 SSDP 响应失败: {ex.Message}");
        }
    }

    private async Task<DlnaDevice?> GetDeviceInfoAsync(string location, IPAddress ipAddress)
    {
        try
        {
            using var httpClient = new System.Net.Http.HttpClient();
            httpClient.Timeout = TimeSpan.FromSeconds(5);

            var xml = await httpClient.GetStringAsync(location);
            var doc = XDocument.Parse(xml);

            var ns = doc.Root?.Name.Namespace;
            if (ns == null) return null;

            var deviceElement = doc.Root?.Element(ns + "device");
            if (deviceElement == null) return null;

            var device = new DlnaDevice
            {
                Name = deviceElement.Element(ns + "friendlyName")?.Value ?? "Unknown Device",
                Uuid = deviceElement.Element(ns + "UDN")?.Value ?? Guid.NewGuid().ToString(),
                Location = location,
                IpAddress = ipAddress,
                ModelName = deviceElement.Element(ns + "modelName")?.Value ?? "",
                Manufacturer = deviceElement.Element(ns + "manufacturer")?.Value ?? ""
            };

            return device;
        }
        catch (Exception ex)
        {
            System.Diagnostics.Debug.WriteLine($"获取设备信息失败: {ex.Message}");
            return null;
        }
    }

    /// <summary>
    /// 投屏到设备
    /// </summary>
    public async Task<bool> CastToDeviceAsync(DlnaDevice device, string mediaUrl, string title = "")
    {
        try
        {
            CastStatusChanged?.Invoke(this, "正在连接设备...");

            // 获取 AVTransport 服务 URL
            var controlUrl = await GetAVTransportControlUrlAsync(device.Location);
            if (string.IsNullOrEmpty(controlUrl))
            {
                CastStatusChanged?.Invoke(this, "获取设备控制地址失败");
                return false;
            }

            // 设置 AV Transport URI
            var setUriSuccess = await SetAVTransportURIAsync(controlUrl, mediaUrl, title);
            if (!setUriSuccess)
            {
                CastStatusChanged?.Invoke(this, "设置媒体地址失败");
                return false;
            }

            // 开始播放
            var playSuccess = await PlayAsync(controlUrl);
            if (!playSuccess)
            {
                CastStatusChanged?.Invoke(this, "开始播放失败");
                return false;
            }

            CastStatusChanged?.Invoke(this, "投屏成功");
            return true;
        }
        catch (Exception ex)
        {
            CastStatusChanged?.Invoke(this, $"投屏失败: {ex.Message}");
            System.Diagnostics.Debug.WriteLine($"投屏失败: {ex.Message}");
            return false;
        }
    }

    private async Task<string> GetAVTransportControlUrlAsync(string deviceLocation)
    {
        try
        {
            using var httpClient = new System.Net.Http.HttpClient();
            var xml = await httpClient.GetStringAsync(deviceLocation);
            var doc = XDocument.Parse(xml);

            var ns = doc.Root?.Name.Namespace;
            var serviceList = doc.Descendants(ns + "service");

            foreach (var service in serviceList)
            {
                var serviceType = service.Element(ns + "serviceType")?.Value;
                if (serviceType?.Contains("AVTransport") == true)
                {
                    var controlUrl = service.Element(ns + "controlURL")?.Value;
                    if (!string.IsNullOrEmpty(controlUrl))
                    {
                        var baseUri = new Uri(deviceLocation);
                        return new Uri(baseUri, controlUrl).ToString();
                    }
                }
            }
        }
        catch (Exception ex)
        {
            System.Diagnostics.Debug.WriteLine($"获取控制地址失败: {ex.Message}");
        }

        return string.Empty;
    }

    private async Task<bool> SetAVTransportURIAsync(string controlUrl, string mediaUrl, string title)
    {
        var soapAction = "\"urn:schemas-upnp-org:service:AVTransport:1#SetAVTransportURI\"";
        var soapBody = $@"<?xml version=""1.0"" encoding=""utf-8""?>
<s:Envelope xmlns:s=""http://schemas.xmlsoap.org/soap/envelope/"" s:encodingStyle=""http://schemas.xmlsoap.org/soap/encoding/"">
  <s:Body>
    <u:SetAVTransportURI xmlns:u=""urn:schemas-upnp-org:service:AVTransport:1"">
      <InstanceID>0</InstanceID>
      <CurrentURI>{System.Security.SecurityElement.Escape(mediaUrl)}</CurrentURI>
      <CurrentURIMetaData></CurrentURIMetaData>
    </u:SetAVTransportURI>
  </s:Body>
</s:Envelope>";

        return await SendSoapRequestAsync(controlUrl, soapAction, soapBody);
    }

    private async Task<bool> PlayAsync(string controlUrl)
    {
        var soapAction = "\"urn:schemas-upnp-org:service:AVTransport:1#Play\"";
        var soapBody = @"<?xml version=""1.0"" encoding=""utf-8""?>
<s:Envelope xmlns:s=""http://schemas.xmlsoap.org/soap/envelope/"" s:encodingStyle=""http://schemas.xmlsoap.org/soap/encoding/"">
  <s:Body>
    <u:Play xmlns:u=""urn:schemas-upnp-org:service:AVTransport:1"">
      <InstanceID>0</InstanceID>
      <Speed>1</Speed>
    </u:Play>
  </s:Body>
</s:Envelope>";

        return await SendSoapRequestAsync(controlUrl, soapAction, soapBody);
    }

    private async Task<bool> SendSoapRequestAsync(string url, string soapAction, string soapBody)
    {
        try
        {
            using var httpClient = new System.Net.Http.HttpClient();
            var content = new System.Net.Http.StringContent(soapBody, Encoding.UTF8, "text/xml");
            content.Headers.Add("SOAPAction", soapAction);

            var response = await httpClient.PostAsync(url, content);
            return response.IsSuccessStatusCode;
        }
        catch (Exception ex)
        {
            System.Diagnostics.Debug.WriteLine($"发送 SOAP 请求失败: {ex.Message}");
            return false;
        }
    }

    /// <summary>
    /// 停止投屏
    /// </summary>
    public async Task<bool> StopCastAsync(DlnaDevice device)
    {
        try
        {
            var controlUrl = await GetAVTransportControlUrlAsync(device.Location);
            if (string.IsNullOrEmpty(controlUrl))
            {
                return false;
            }

            var soapAction = "\"urn:schemas-upnp-org:service:AVTransport:1#Stop\"";
            var soapBody = @"<?xml version=""1.0"" encoding=""utf-8""?>
<s:Envelope xmlns:s=""http://schemas.xmlsoap.org/soap/envelope/"" s:encodingStyle=""http://schemas.xmlsoap.org/soap/encoding/"">
  <s:Body>
    <u:Stop xmlns:u=""urn:schemas-upnp-org:service:AVTransport:1"">
      <InstanceID>0</InstanceID>
    </u:Stop>
  </s:Body>
</s:Envelope>";

            return await SendSoapRequestAsync(controlUrl, soapAction, soapBody);
        }
        catch (Exception ex)
        {
            System.Diagnostics.Debug.WriteLine($"停止投屏失败: {ex.Message}");
            return false;
        }
    }

    public void Dispose()
    {
        _udpClient?.Close();
        _udpClient?.Dispose();
    }
}
