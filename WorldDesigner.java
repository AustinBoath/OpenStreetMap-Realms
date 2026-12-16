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
  JPanel panel=new JPanel(new GridLayout(0,1,6,6));panel.setPreferredSize(new Dimension(440,410));
  panel.add(new JLabel("World type"));panel.add(mode);panel.add(countLabel);panel.add(count);
  panel.add(sizeLabel);panel.add(size);panel.add(latLabel);panel.add(latitude);
  panel.add(new JLabel("Single country longitude is fixed at 0°."));
  JComboBox<String> relief=new JComboBox<>(new String[]{"Mixed terrain","Lowlands","Mountain ranges","Rugged coast"});
  JTextField seed=new JTextField(Long.toString(new java.util.Random().nextLong()));
  JButton shuffle=new JButton("New seed");
  JPanel controls=new JPanel(new BorderLayout(8,0));
  controls.add(seed);controls.add(shuffle,BorderLayout.EAST);
  panel.add(relief);panel.add(controls);
  JLabel preview=new JLabel("Select Single country for a preview",SwingConstants.CENTER);
  preview.setPreferredSize(new Dimension(260,260));
  JPanel designer=new JPanel(new BorderLayout(12,0));
  designer.add(panel);designer.add(preview,BorderLayout.EAST);
  Timer redraw=new Timer(160,e->{
   if(mode.getSelectedIndex()!=1)return;
   try{
    CountryTerrain terrain=new CountryTerrain(Long.parseLong(seed.getText().trim()),area(size.getValue()),latitude.getValue(),relief.getSelectedIndex());
    preview.setText(null);preview.setIcon(new ImageIcon(terrain.preview()));
   }catch(NumberFormatException bad){preview.setIcon(null);preview.setText("Enter a signed 64-bit integer");}
  });
  redraw.setRepeats(false);
  shuffle.addActionListener(e->seed.setText(Long.toString(new java.util.Random().nextLong())));
  seed.getDocument().addDocumentListener(new javax.swing.event.DocumentListener(){
   public void changedUpdate(javax.swing.event.DocumentEvent e){redraw.restart();}
   public void insertUpdate(javax.swing.event.DocumentEvent e){redraw.restart();}
   public void removeUpdate(javax.swing.event.DocumentEvent e){redraw.restart();}
  });
  relief.addActionListener(e->redraw.restart());
  Runnable refresh=()->{boolean single=mode.getSelectedIndex()==1;count.setEnabled(!single);latitude.setEnabled(single);
   seed.setEnabled(single);shuffle.setEnabled(single);relief.setEnabled(single);
   if(single)redraw.restart();
   else{preview.setIcon(null);preview.setText("Select Single country for a preview");}
   sizeLabel.setText(single?"Size: "+area(size.getValue())+" km²":"Size: "+(50+size.getValue()/2)+"% continental scale");
   latLabel.setText("Latitude: "+latitude.getValue()+"°");};
  mode.addActionListener(e->refresh.run());size.addChangeListener(e->refresh.run());latitude.addChangeListener(e->refresh.run());refresh.run();
  while(true){
   int choice=JOptionPane.showConfirmDialog(parent,designer,"World Designer",JOptionPane.OK_CANCEL_OPTION,JOptionPane.PLAIN_MESSAGE);
   redraw.stop();
   if(choice!=JOptionPane.OK_OPTION)return null;
   if(mode.getSelectedIndex()!=1) break;
   try{Long.parseLong(seed.getText().trim());break;}
   catch(NumberFormatException bad){JOptionPane.showMessageDialog(parent,"Enter a whole number or choose New seed.");}
  }
  return mode.getSelectedIndex()==1?"RANDOM_COUNTRY_"+area(size.getValue())+"_"+latitude.getValue()+"_"+relief.getSelectedIndex()+"_"+Long.parseLong(seed.getText().trim()):"RANDOM_CONTINENTAL_"+count.getValue()+"_"+(50+size.getValue()/2);
 }
 static long area(int value){return Math.round(10*Math.pow(26800,value/100.0));}
}
