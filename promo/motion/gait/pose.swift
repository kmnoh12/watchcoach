import Vision
import AppKit
let dir = CommandLine.arguments[1]
var out: [[String: [Double]]] = []
for f in try! FileManager.default.contentsOfDirectory(atPath: dir).filter({ $0.hasSuffix(".png") }).sorted() {
    let cg = NSImage(contentsOfFile: dir + "/" + f)!.cgImage(forProposedRect: nil, context: nil, hints: nil)!
    let r = VNDetectHumanBodyPoseRequest()
    try! VNImageRequestHandler(cgImage: cg).perform([r])
    var row: [String: [Double]] = [:]
    if let o = r.results?.first, let pts = try? o.recognizedPoints(.all) {
        for (k, p) in pts { row[k.rawValue.rawValue] = [p.location.x * Double(cg.width), (1 - p.location.y) * Double(cg.height), Double(p.confidence)] }
    }
    out.append(row)
}
print(String(data: try! JSONSerialization.data(withJSONObject: out), encoding: .utf8)!)
