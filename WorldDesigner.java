package realms;
import javax.swing.*;
import java.awt.*;
final class WorldDesigner {
 static String show(Component parent){
  JComboBox<String> mode=new JComboBox<>(new String[]{"Continental world","Single country"});
  JSlider count=new JSlider(4,8,6),size=new JSlider(0,100,50),latitude=new JSlider(-65,65,20);
  count.setMajorTickSpacing(1);count.setPaintLabels(true);count.setSnapToTicks(true);
  latitude.setMajorTickSpacing(25);latitude.setPaintLabels(true);
  JLabel sizeLabel=new JLabel(),latLabel=new JLabel(),countLabel=new JLabel("Continents");
  JPanel panel=new JPanel(new GridLayout(0,1,6,6));panel.setPreferredSize(new Dimension(480,340));
  panel.add(new JLabel("World type"));panel.add(mode);panel.add(countLabel);panel.add(count);
  panel.add(sizeLabel);panel.add(size);panel.add(latLabel);panel.add(latitude);
  panel.add(new JLabel("Single country longitude is fixed at 0°."));
  Runnable refresh=()->{boolean single=mode.getSelectedIndex()==1;count.setEnabled(!single);latitude.setEnabled(single);
   sizeLabel.setText(single?"Size: "+area(size.getValue())+" km²":"Size: "+(50+size.getValue()/2)+"% continental scale");
   latLabel.setText("Latitude: "+latitude.getValue()+"°");};
  mode.addActionListener(e->refresh.run());size.addChangeListener(e->refresh.run());latitude.addChangeListener(e->refresh.run());refresh.run();
  if(JOptionPane.showConfirmDialog(parent,panel,"World Designer",JOptionPane.OK_CANCEL_OPTION,JOptionPane.PLAIN_MESSAGE)!=JOptionPane.OK_OPTION)return null;
  return mode.getSelectedIndex()==1?"RANDOM_COUNTRY_"+area(size.getValue())+"_"+latitude.getValue():"RANDOM_CONTINENTAL_"+count.getValue()+"_"+(50+size.getValue()/2);
 }
 static long area(int value){return Math.round(10*Math.pow(26800,value/100.0));}
}
