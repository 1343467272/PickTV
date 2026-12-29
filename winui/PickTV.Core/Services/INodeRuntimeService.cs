using System.Threading.Tasks;

namespace PickTV.Core.Services;

public interface INodeRuntimeService
{
    Task<bool> EnsureRuntimeAsync();
    Task<string> GetNodePathAsync();
    Task<string> GetNodeVersionAsync();
    Task<bool> IsNodeAvailableAsync();
    string GetRuntimeDirectory();
    Task<string> GetNodeExecutablePathAsync();
}
