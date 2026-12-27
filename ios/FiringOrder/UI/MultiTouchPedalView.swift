import SwiftUI
import UIKit

/// True UIKit multi-touch pedal surface so holding Brake + Gas simultaneously triggers Launch Control.
struct MultiTouchPedalView: UIViewRepresentable {
    let label: String
    let value: Double
    let color: UIColor
    let proportional: Bool
    let minPress: Double
    let onChange: (Double) -> Void

    func makeUIView(context: Context) -> PedalTouchUIView {
        let view = PedalTouchUIView()
        view.isMultipleTouchEnabled = true
        view.configure(label: label, color: color, proportional: proportional, minPress: minPress, onChange: onChange)
        return view
    }

    func updateUIView(_ uiView: PedalTouchUIView, context: Context) {
        uiView.configure(label: label, color: color, proportional: proportional, minPress: minPress, onChange: onChange)
        uiView.setDisplayValue(value)
    }
}

final class PedalTouchUIView: UIView {
    private let fillLayer = CALayer()
    private let valueLabel = UILabel()
    private let nameLabel = UILabel()
    private let grooveStack = UIStackView()

    private var accentColor: UIColor = .systemGreen
    private var proportional: Bool = true
    private var minPress: Double = 0.18
    private var onChange: ((Double) -> Void)?
    private var currentValue: Double = 0
    private var activeTouches: [ObjectIdentifier: Double] = [:]

    override init(frame: CGRect) {
        super.init(frame: frame)
        backgroundColor = UIColor(red: 23/255, green: 28/255, blue: 36/255, alpha: 1)
        layer.cornerRadius = 14
        layer.borderWidth = 1
        layer.borderColor = UIColor(red: 40/255, green: 49/255, blue: 64/255, alpha: 1).cgColor
        clipsToBounds = true

        layer.addSublayer(fillLayer)

        grooveStack.axis = .vertical
        grooveStack.distribution = .equalSpacing
        grooveStack.isUserInteractionEnabled = false
        for _ in 0..<5 {
            let bar = UIView()
            bar.backgroundColor = UIColor(red: 40/255, green: 49/255, blue: 64/255, alpha: 0.55)
            bar.layer.cornerRadius = 1.5
            bar.translatesAutoresizingMaskIntoConstraints = false
            bar.heightAnchor.constraint(equalToConstant: 3).isActive = true
            grooveStack.addArrangedSubview(bar)
        }
        grooveStack.translatesAutoresizingMaskIntoConstraints = false
        addSubview(grooveStack)

        valueLabel.font = UIFont.monospacedDigitSystemFont(ofSize: 16, weight: .bold)
        valueLabel.textAlignment = .center
        valueLabel.isUserInteractionEnabled = false
        valueLabel.translatesAutoresizingMaskIntoConstraints = false
        addSubview(valueLabel)

        nameLabel.font = UIFont.systemFont(ofSize: 11, weight: .bold)
        nameLabel.textAlignment = .center
        nameLabel.isUserInteractionEnabled = false
        nameLabel.translatesAutoresizingMaskIntoConstraints = false
        addSubview(nameLabel)

        NSLayoutConstraint.activate([
            grooveStack.leadingAnchor.constraint(equalTo: leadingAnchor, constant: 16),
            grooveStack.trailingAnchor.constraint(equalTo: trailingAnchor, constant: -16),
            grooveStack.topAnchor.constraint(equalTo: topAnchor, constant: 18),
            grooveStack.bottomAnchor.constraint(equalTo: bottomAnchor, constant: -52),

            nameLabel.bottomAnchor.constraint(equalTo: bottomAnchor, constant: -12),
            nameLabel.centerXAnchor.constraint(equalTo: centerXAnchor),

            valueLabel.bottomAnchor.constraint(equalTo: nameLabel.topAnchor, constant: -2),
            valueLabel.centerXAnchor.constraint(equalTo: centerXAnchor),
        ])
    }

    required init?(coder: NSCoder) { fatalError("init(coder:) has not been implemented") }

    func configure(label: String, color: UIColor, proportional: Bool, minPress: Double, onChange: @escaping (Double) -> Void) {
        self.nameLabel.text = label
        self.accentColor = color
        self.proportional = proportional
        self.minPress = minPress
        self.onChange = onChange
        updateAppearance()
    }

    func setDisplayValue(_ value: Double) {
        currentValue = min(max(value, 0), 1)
        updateAppearance()
    }

    override func layoutSubviews() {
        super.layoutSubviews()
        layoutFill()
    }

    private func layoutFill() {
        CATransaction.begin()
        CATransaction.setDisableActions(true)
        let h = bounds.height * CGFloat(currentValue)
        fillLayer.frame = CGRect(x: 0, y: bounds.height - h, width: bounds.width, height: h)
        fillLayer.backgroundColor = accentColor.withAlphaComponent(0.30).cgColor
        CATransaction.commit()
    }

    private func updateAppearance() {
        let active = currentValue > 0.02
        layer.borderWidth = active ? 2 : 1
        layer.borderColor = (active ? accentColor : UIColor(red: 40/255, green: 49/255, blue: 64/255, alpha: 1)).cgColor
        valueLabel.text = "\(Int((currentValue * 100).rounded()))%"
        valueLabel.textColor = active ? accentColor : UIColor(red: 100/255, green: 116/255, blue: 139/255, alpha: 1)
        nameLabel.textColor = active ? UIColor(red: 241/255, green: 245/255, blue: 249/255, alpha: 1) : UIColor(red: 148/255, green: 163/255, blue: 184/255, alpha: 1)
        layoutFill()
    }

    private func level(for touch: UITouch) -> Double {
        guard proportional, bounds.height > 0 else { return 1.0 }
        let y = touch.location(in: self).y
        let frac = min(max(1.0 - Double(y / bounds.height), 0.0), 1.0)
        return min(max(minPress + frac * (1.0 - minPress), 0.0), 1.0)
    }

    private func emitMax() {
        let val = activeTouches.values.max() ?? 0.0
        currentValue = val
        updateAppearance()
        onChange?(val)
    }

    override func touchesBegan(_ touches: Set<UITouch>, with event: UIEvent?) {
        for t in touches { activeTouches[ObjectIdentifier(t)] = level(for: t) }
        emitMax()
    }

    override func touchesMoved(_ touches: Set<UITouch>, with event: UIEvent?) {
        for t in touches { activeTouches[ObjectIdentifier(t)] = level(for: t) }
        emitMax()
    }

    override func touchesEnded(_ touches: Set<UITouch>, with event: UIEvent?) {
        for t in touches { activeTouches.removeValue(forKey: ObjectIdentifier(t)) }
        emitMax()
    }

    override func touchesCancelled(_ touches: Set<UITouch>, with event: UIEvent?) {
        for t in touches { activeTouches.removeValue(forKey: ObjectIdentifier(t)) }
        emitMax()
    }
}
