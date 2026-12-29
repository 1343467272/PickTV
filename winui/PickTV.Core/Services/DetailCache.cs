using System;
using System.Collections.Generic;
using PickTV.Core.Models;

namespace PickTV.Core.Services;

/// <summary>
/// 详情结果的小型内存 LRU（对齐安卓 <c>DetailCache</c>）。
///
/// <para>从列表点进详情时会重新拉一次 detail（站点 → id）才知道剧集。列表点击预热把结果放这里，
/// 详情页即可立即渲染；条目按“取用即消费”语义取出，避免陈旧剧集列表被重放。严格按条数封顶。</para>
/// </summary>
public sealed class DetailCache
{
    private const int MaxEntries = 40;

    private readonly object _gate = new();
    private readonly Dictionary<string, LinkedListNode<Entry>> _nodes = new(StringComparer.Ordinal);
    private readonly LinkedList<Entry> _order = new();

    public static string BuildKey(string? siteKey, string? id) =>
        (siteKey ?? string.Empty) + "|" + (id ?? string.Empty);

    /// <summary>取出并消费缓存详情；没有时返回 null。</summary>
    public VodItem? Take(string? siteKey, string? id)
    {
        var key = BuildKey(siteKey, id);
        lock (_gate)
        {
            if (!_nodes.TryGetValue(key, out var node))
            {
                return null;
            }

            _nodes.Remove(key);
            _order.Remove(node);
            return node.Value.Item;
        }
    }

    /// <summary>读取但不消费缓存详情；没有时返回 null。用于预加载链路里复用已取到的详情。</summary>
    public VodItem? TryGet(string? siteKey, string? id)
    {
        var key = BuildKey(siteKey, id);
        lock (_gate)
        {
            if (!_nodes.TryGetValue(key, out var node))
            {
                return null;
            }

            // 视为最近使用（不消费）。
            _order.Remove(node);
            _order.AddFirst(node);
            return node.Value.Item;
        }
    }

    /// <summary>缓存详情；已存在同键时替换。</summary>
    public void Put(string? siteKey, string? id, VodItem? item)
    {
        if (item == null)
        {
            return;
        }

        var key = BuildKey(siteKey, id);
        if (key == "|")
        {
            return;
        }

        lock (_gate)
        {
            if (_nodes.TryGetValue(key, out var existing))
            {
                _order.Remove(existing);
                _nodes.Remove(key);
            }

            var node = _order.AddFirst(new Entry(key, item));
            _nodes[key] = node;

            while (_order.Count > MaxEntries)
            {
                var last = _order.Last;
                if (last == null)
                {
                    break;
                }

                _order.RemoveLast();
                _nodes.Remove(last.Value.Key);
            }
        }
    }

    /// <summary>是否已有缓存（不消费）。</summary>
    public bool Contains(string? siteKey, string? id)
    {
        lock (_gate)
        {
            return _nodes.ContainsKey(BuildKey(siteKey, id));
        }
    }

    public int Count
    {
        get
        {
            lock (_gate)
            {
                return _order.Count;
            }
        }
    }

    public void Clear()
    {
        lock (_gate)
        {
            _nodes.Clear();
            _order.Clear();
        }
    }

    private sealed record Entry(string Key, VodItem Item);
}
